package com.TopMob.bookmt.domain.usecase

import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.tts.TextAnalyzer
import com.TopMob.bookmt.domain.tts.TtsEngine
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import javax.inject.Inject

/** Reads lazily from the requested block; phrase offsets always refer to unmodified source text. */
class ReadAloudUseCase {
    private val engine: TtsEngine
    private val analyzer: TextAnalyzer?

    @Inject
    constructor(engine: TtsEngine, analyzer: TextAnalyzer) {
        this.engine = engine
        this.analyzer = analyzer
    }

    constructor(engine: TtsEngine) {
        this.engine = engine
        this.analyzer = null
    }

    val state get() = engine.state
    suspend fun prepare(assignment: VoiceAssignment, bookId: Long? = null) = engine.prepare(assignment, bookId)
    suspend fun start(
        content: BookContent,
        fromOffset: Int,
        sentencePauseMs: Int = 320,
        paragraphPauseMs: Int = 650,
        multiVoice: Boolean = false,
    ) = engine.speak(flow {
        val first = content.chapterIndexAt(fromOffset).coerceAtLeast(0)
        val activeAnalyzer = if (multiVoice) analyzer else null
        for (index in first until content.chapters.size) {
            val chapter = content.chapters[index]
            if (chapter.auxiliary && content.descriptor(first)?.auxiliary != true) continue
            val text = chapter.text
            val startInChapter = (fromOffset - chapter.startOffset).coerceIn(0, text.length)
            val isEndOfSource = index == content.chapters.lastIndex ||
                content.descriptor(index + 1)?.sourceId != chapter.sourceId
            if (activeAnalyzer != null) {
                emitAnalyzedChapter(
                    analyzer = activeAnalyzer,
                    text = text,
                    chapterStartOffset = chapter.startOffset,
                    startInChapter = startInChapter,
                    isEndOfSource = isEndOfSource,
                    sentencePauseMs = sentencePauseMs,
                    paragraphPauseMs = paragraphPauseMs,
                )
            } else {
                emitSingleVoiceRange(
                    text = text,
                    baseOffset = chapter.startOffset,
                    startIndex = startInChapter,
                    role = SpeakerRole.NARRATOR,
                    speakerName = null,
                    isEndOfSource = isEndOfSource,
                    sentencePauseMs = sentencePauseMs,
                    paragraphPauseMs = paragraphPauseMs,
                    nextRole = null,
                )
            }
        }
    })

    private suspend fun FlowCollector<TextSegment>.emitAnalyzedChapter(
        analyzer: TextAnalyzer,
        text: String,
        chapterStartOffset: Int,
        startInChapter: Int,
        isEndOfSource: Boolean,
        sentencePauseMs: Int,
        paragraphPauseMs: Int,
    ) {
        var chunkStart = startInChapter
        while (chunkStart < text.length) {
            val maxChunkEnd = minOf(chunkStart + ANALYZE_CHUNK_CHARS, text.length)
            val chunkEnd = if (maxChunkEnd == text.length) {
                text.length
            } else {
                val nl = text.lastIndexOf('\n', maxChunkEnd - 1)
                if (nl > chunkStart) nl + 1 else maxChunkEnd
            }
            val chunk = text.substring(chunkStart, chunkEnd)
            val analyzed = analyzer.analyze(chunk, chapterStartOffset + chunkStart)
            for (segIdx in analyzed.indices) {
                val seg = analyzed[segIdx]
                val nextRole = analyzed.getOrNull(segIdx + 1)?.role
                val isLastSegmentInChapter = chunkEnd == text.length && segIdx == analyzed.lastIndex
                emitSingleVoiceRange(
                    text = seg.text,
                    baseOffset = seg.startOffset,
                    startIndex = 0,
                    role = seg.role,
                    speakerName = seg.speakerName,
                    isEndOfSource = isEndOfSource && isLastSegmentInChapter,
                    sentencePauseMs = sentencePauseMs,
                    paragraphPauseMs = paragraphPauseMs,
                    nextRole = nextRole,
                )
            }
            chunkStart = chunkEnd
        }
    }

    private suspend fun FlowCollector<TextSegment>.emitSingleVoiceRange(
        text: String,
        baseOffset: Int,
        startIndex: Int,
        role: SpeakerRole,
        speakerName: String?,
        isEndOfSource: Boolean,
        sentencePauseMs: Int,
        paragraphPauseMs: Int,
        nextRole: SpeakerRole?,
    ) {
        var cursor = startIndex
        while (cursor < text.length) {
            while (cursor < text.length && (text[cursor].isWhitespace() || text[cursor] == '\uFFFC')) cursor++
            if (cursor == text.length) break
            val end = speechBoundary(text, cursor)
            val raw = text.substring(cursor, end)
            val batch = raw.trimEnd().replace('\uFFFC', ' ').replace("\u00AD", "")
            var next = end
            while (next < text.length && text[next].isWhitespace()) next++
            val contentEnd = cursor + raw.trimEnd().length
            val trailingWhitespace = text.substring(contentEnd, next)
            val newlineCount = trailingWhitespace.count { it == '\n' }
            val hasNewline = newlineCount > 0
            val stripped = raw.trimEnd().trimEnd('"', '\'', '»', '«', '”', '“', '’', '‘', '›', '‹', ')', ']', '}')
            val sentence = stripped.lastOrNull() in SENTENCE_END
            val clause = stripped.lastOrNull() in CLAUSE_END
            val nextChar = if (next < text.length) text[next] else null
            val nextIsNewUtterance = nextChar != null && (
                nextChar in NEW_UTTERANCE_START || nextChar.isUpperCase()
            )
            val isTitleOrHeading = hasNewline && raw.trim().length <= 60 && !raw.contains('.')
            val isEndOfBlock = end == text.length && isEndOfSource
            val reachesEndOfRange = next >= text.length
            val isRoleSwitch = reachesEndOfRange && nextRole != null && nextRole != role
            val paragraph = isEndOfBlock || (reachesEndOfRange && !isRoleSwitch && (nextRole == null || hasNewline)) ||
                (hasNewline && (newlineCount >= 2 || sentence || isTitleOrHeading || nextIsNewUtterance))
            val pause = when {
                paragraph -> paragraphPauseMs
                isRoleSwitch && (role == SpeakerRole.NARRATOR || nextRole == SpeakerRole.NARRATOR) ->
                    maxOf(100, minOf(150, sentencePauseMs))
                isRoleSwitch -> maxOf(180, sentencePauseMs)
                sentence -> sentencePauseMs
                clause -> maxOf(160, (sentencePauseMs * 0.65f).toInt())
                hasNewline -> maxOf(140, (sentencePauseMs * 0.5f).toInt())
                else -> 120
            }
            if (batch.any(Char::isLetterOrDigit)) emit(
                TextSegment(
                    text = batch,
                    role = role,
                    startOffset = baseOffset + cursor,
                    speakerName = speakerName,
                    sourceEndOffset = baseOffset + contentEnd,
                    pauseAfterMs = pause,
                ),
            )
            cursor = next
        }
    }

    fun pause() = engine.pause()
    fun resume() = engine.resume()
    fun stop() = engine.stop()
    fun release() = engine.release()

    fun adjacentPhraseOffset(content: BookContent, currentOffset: Int, direction: Int): Int? {
        if (direction == 0 || content.chapters.isEmpty()) return null
        val chapterIdx = content.chapterIndexAt(currentOffset).coerceIn(0, content.chapters.lastIndex)
        val chapter = content.chapters[chapterIdx]
        val starts = phraseStartsInChapter(chapter.text, chapter.startOffset)
        if (starts.isEmpty()) return null

        var idx = starts.indexOfLast { it <= currentOffset }.coerceAtLeast(0)
        if (direction > 0) {
            if (idx + 1 < starts.size) return starts[idx + 1]
            for (nextCh in chapterIdx + 1 until content.chapters.size) {
                val ch = content.chapters[nextCh]
                if (ch.auxiliary) continue
                val nextStarts = phraseStartsInChapter(ch.text, ch.startOffset)
                if (nextStarts.isNotEmpty()) return nextStarts.first()
            }
            return null
        } else {
            if (idx > 0) return starts[idx - 1]
            for (prevCh in chapterIdx - 1 downTo 0) {
                val ch = content.chapters[prevCh]
                if (ch.auxiliary) continue
                val prevStarts = phraseStartsInChapter(ch.text, ch.startOffset)
                if (prevStarts.isNotEmpty()) return prevStarts.last()
            }
            return starts.first()
        }
    }

    private fun phraseStartsInChapter(text: String, baseOffset: Int): List<Int> {
        val starts = ArrayList<Int>(32)
        var cursor = 0
        while (cursor < text.length) {
            while (cursor < text.length && text[cursor].isWhitespace()) cursor++
            if (cursor >= text.length) break
            val next = speechBoundary(text, cursor)
            if (text.substring(cursor, next).any(Char::isLetterOrDigit)) {
                starts += baseOffset + cursor
            }
            if (next <= cursor) break
            cursor = next
        }
        return starts
    }

    private companion object {
        const val ANALYZE_CHUNK_CHARS = 4096
    }
}

/** Split on the first real phrase end, excluding decimals, initials and common Russian abbreviations. */
internal fun speechBoundary(text: String, start: Int, limit: Int = 240): Int {
    val hardEnd = minOf(start + limit, text.length)
    var i = start
    while (i < hardEnd) {
        val c = text[i]
        if (c == '\n' && i > start) return i + 1
        if (c in ".!?…") {
            var end = i + 1
            while (end < text.length && text[end] in ".!?…\"'»«”’‘›‹)]}") end++
            val boundary = end == text.length || text[end].isWhitespace()
            val word = text.substring(start, i).takeLastWhile { it.isLetter() }.lowercase()
            val abbreviation = c == '.' && ((word.length == 1 && word.firstOrNull()?.isLetter() == true) || word in ABBREVIATIONS)
            if (boundary && !abbreviation && end <= hardEnd) return end
        }
        i++
    }
    if (hardEnd == text.length) return hardEnd
    // Prefer a natural clause break (comma, semicolon, colon, dash) over an arbitrary space.
    val minClause = start + limit / 3
    val clause = (hardEnd - 1 downTo minClause).firstOrNull { idx ->
        text[idx] in CLAUSE_END && (idx + 1 == text.length || text[idx + 1].isWhitespace())
    }
    if (clause != null) return clause + 1
    var end = hardEnd
    val space = (end - 1 downTo start + 1).firstOrNull { text[it].isWhitespace() }
    if (space != null) return space + 1
    if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
    return end
}
private val SENTENCE_END = setOf('.', '!', '?', '…')
private val CLAUSE_END = setOf(':', ';', '—', '–', ',')
private val NEW_UTTERANCE_START = setOf('—', '–', '-', '«', '"', '“', '„')
private val ABBREVIATIONS = setOf("г", "ул", "д", "стр", "рис", "им", "т", "п", "др", "пр", "руб", "коп", "мин", "сек", "проф", "доц", "акад", "тов", "см", "тел", "fig", "mr", "mrs", "dr", "etc")
