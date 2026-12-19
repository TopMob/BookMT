package com.TopMob.bookmt.domain.usecase

import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.tts.TextAnalyzer
import com.TopMob.bookmt.domain.tts.TtsEngine
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.lastOrNull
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
    ) = engine.speak(segments(content, fromOffset, multiVoice, sentencePauseMs, paragraphPauseMs))

    private fun segments(
        content: BookContent,
        fromOffset: Int,
        multiVoice: Boolean,
        sentencePauseMs: Int = 320,
        paragraphPauseMs: Int = 650,
        singleChapter: Int? = null,
    ) = flow {
        val first = singleChapter ?: content.chapterIndexAt(fromOffset).coerceAtLeast(0)
        val activeAnalyzer = if (multiVoice) analyzer else null
        for (index in first..(singleChapter ?: content.chapters.lastIndex)) {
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
    }

    private suspend fun FlowCollector<TextSegment>.emitAnalyzedChapter(
        analyzer: TextAnalyzer,
        text: String,
        chapterStartOffset: Int,
        startInChapter: Int,
        isEndOfSource: Boolean,
        sentencePauseMs: Int,
        paragraphPauseMs: Int,
    ) {
        var chunkStart = 0
        while (chunkStart < text.length) {
            val maxChunkEnd = minOf(chunkStart + ANALYZE_CHUNK_CHARS, text.length)
            val chunkEnd = if (maxChunkEnd == text.length) {
                text.length
            } else {
                val nl = text.lastIndexOf('\n', maxChunkEnd - 1)
                val space = if (nl > chunkStart) nl else
                    (maxChunkEnd - 1 downTo chunkStart + 1).firstOrNull { text[it].isWhitespace() }
                when {
                    space != null -> space + 1
                    text[maxChunkEnd - 1].isHighSurrogate() -> maxChunkEnd - 1
                    else -> maxChunkEnd
                }
            }
            if (chunkEnd <= startInChapter) {
                chunkStart = chunkEnd
                continue
            }
            val chunk = text.substring(chunkStart, chunkEnd)
            val analyzed = analyzer.analyze(chunk, chapterStartOffset + chunkStart)
            for (segIdx in analyzed.indices) {
                val seg = analyzed[segIdx]
                val nextRole = analyzed.getOrNull(segIdx + 1)?.role
                val isLastSegmentInChapter = chunkEnd == text.length && segIdx == analyzed.lastIndex
                emitSingleVoiceRange(
                    text = seg.text,
                    chapterText = text,
                    rangeStart = seg.startOffset - chapterStartOffset,
                    baseOffset = seg.startOffset,
                    startIndex = (chapterStartOffset + startInChapter - seg.startOffset).coerceAtLeast(0),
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
        chapterText: String = text,
        rangeStart: Int = 0,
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
            val reachesEndOfRange = next >= text.length
            val isEndOfBlock = reachesEndOfRange && isEndOfSource
            val isRoleSwitch = reachesEndOfRange && nextRole != null && nextRole != role
            val verseBreak = newlineCount == 1 && !isRoleSwitch && !isEndOfBlock &&
                isVerseBreak(chapterText, rangeStart + contentEnd)
            val paragraph = isEndOfBlock || (reachesEndOfRange && !isRoleSwitch && hasNewline) ||
                (hasNewline && (newlineCount >= 2 || sentence || isTitleOrHeading || nextIsNewUtterance))
            val pause = when {
                verseBreak -> if (sentence) sentencePauseMs else sentencePauseMs * 3 / 4
                paragraph -> paragraphPauseMs
                !sentence && isRoleSwitch && (role == SpeakerRole.NARRATOR || nextRole == SpeakerRole.NARRATOR) ->
                    minOf(150, sentencePauseMs)
                isRoleSwitch -> sentencePauseMs
                stripped.endsWith('…') || stripped.endsWith("...") -> sentencePauseMs * 3 / 2
                sentence -> sentencePauseMs
                clause -> sentencePauseMs * 2 / 3
                hasNewline -> sentencePauseMs / 2
                else -> minOf(100, sentencePauseMs / 2)
            }
            if (batch.any(Char::isLetterOrDigit)) emit(
                TextSegment(
                    text = batch,
                    role = role,
                    startOffset = baseOffset + cursor,
                    speakerName = speakerName,
                    sourceEndOffset = baseOffset + contentEnd,
                    pauseAfterMs = pause,
                    contextBefore = contextBefore(text, cursor),
                    contextAfter = if (sentence) "" else contextAfter(text, contentEnd),
                    continuesProse = sentencePauseMs == 220 && sentence && !hasNewline &&
                        !reachesEndOfRange && nextChar !in NEW_UTTERANCE_START,
                    linkToNext = when {
                        verseBreak && !sentence -> SpeechLink.VERSE
                        reachesEndOfRange || nextChar in NEW_UTTERANCE_START -> SpeechLink.NONE
                        !hasNewline && batch.endsWith('.') && !batch.endsWith("..") -> SpeechLink.SENTENCE
                        else -> SpeechLink.NONE
                    },
                ),
            )
            cursor = next
        }
    }

    fun pause() = engine.pause()
    fun resume() = engine.resume()
    fun stop() = engine.stop()
    fun release() = engine.release()

    private fun isVerseBreak(text: String, end: Int): Boolean {
        fun verse(line: String) = line.length in 6..60 && line.first() !in NEW_UTTERANCE_START &&
            line.count(Char::isLetter) >= 5 && line.trimEnd { it in SENTENCE_END }.none { it in SENTENCE_END }
        val left = text.substring(maxOf(0, end - 192), end).lines().takeLast(3).map { it.trim() }.takeLastWhile(::verse)
        val right = text.substring(end, minOf(text.length, end + 192)).lineSequence().drop(1).take(3)
            .map { it.trim() }.takeWhile(::verse).toList()
        if (left.isEmpty() || right.isEmpty() || left.size + right.size < 3) return false
        if (left.takeLast(2).all { it.last() in SENTENCE_END }) return false
        return (left + right).count { it.last() !in SENTENCE_END } >= 2
    }

    /** Seek using exactly the same narrator/dialogue ranges as playback. */
    suspend fun adjacentPhraseOffset(
        content: BookContent, currentOffset: Int, direction: Int, multiVoice: Boolean = false,
    ): Int? {
        if (direction == 0 || content.chapters.isEmpty()) return null
        val current = content.chapterIndexAt(currentOffset).coerceIn(content.chapters.indices)
        val indices = if (direction > 0) current..content.chapters.lastIndex else current downTo 0
        for (index in indices) {
            val chapter = content.descriptor(index) ?: continue
            if (index != current && chapter.auxiliary) continue
            val phrases = segments(content, chapter.startOffset, multiVoice, singleChapter = index)
            val target = if (direction > 0) {
                phrases.firstOrNull { it.startOffset > currentOffset }
            } else {
                phrases.takeWhile { it.startOffset < currentOffset }.lastOrNull()
            }
            if (target != null) return target.startOffset
        }
        return null
    }

    private fun contextBefore(text: String, start: Int): String {
        if (start == 0 || !text[start - 1].isWhitespace()) return ""
        val lower = maxOf(0, start - CONTEXT_CHARS)
        var i = start
        while (i > lower && text[i - 1] !in CONTEXT_END) i--
        if (i == lower && i > 0 && !text[i - 1].isWhitespace()) {
            while (i < start && !text[i].isWhitespace()) i++
        }
        return text.substring(i, start).trim()
    }

    private fun contextAfter(text: String, end: Int): String {
        if (end == text.length || !text[end].isWhitespace()) return ""
        val upper = end + minOf(CONTEXT_CHARS, text.length - end)
        var i = end
        while (i < upper && text[i] !in CONTEXT_END) i++
        if (i == upper && i < text.length && !text[i].isWhitespace()) {
            while (i > end && !text[i - 1].isWhitespace()) i--
        }
        return text.substring(end, i).trim()
    }

    private companion object {
        const val CONTEXT_CHARS = 96
        const val CONTEXT_END = ".!?…\n\r"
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
            val ellipsis = c == '…' || text.startsWith("...", i)
            if (ellipsis && (i until end).all { text[it] in ".…" }) {
                var next = end
                while (next < hardEnd && text[next].isWhitespace() && text[next] !in "\r\n") next++
                if (next < hardEnd && text[next].isLowerCase()) {
                    i = end
                    continue
                }
            }
            val word = text.substring(start, i).takeLastWhile { it.isLetter() }.lowercase()
            val singleLetter = word.length == 1 && text[i - 1] != 'я'
            val abbreviation = c == '.' && !ellipsis && (singleLetter || word in ABBREVIATIONS)
            val after = if (abbreviation && boundary) text.substring(end, minOf(end + 12, text.length)).trimStart().firstOrNull() else null
            val endsSentence = after?.isUpperCase() == true && (word in TERMINAL_ABBREVIATIONS ||
                (word == "г" && text.substring(start, i - 1).trimEnd().lastOrNull()?.isDigit() == true) ||
                (word in setOf("д", "п") && text.substring(start, i).contains("т.")))
            if (boundary && (!abbreviation || endsSentence) && end <= hardEnd) return end
            i = end
            continue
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
private val TERMINAL_ABBREVIATIONS = setOf("руб", "коп", "мин", "сек", "др", "etc")
private val ABBREVIATIONS = setOf("г", "ул", "д", "стр", "рис", "им", "т", "п", "др", "пр", "руб", "коп", "мин", "сек", "проф", "доц", "акад", "тов", "см", "тел", "fig", "mr", "mrs", "dr", "etc")
