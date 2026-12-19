package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.SpeechLink
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.model.VoiceAssignment
import com.TopMob.bookmt.domain.model.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class RenderedSpeech(
    val segment: TextSegment,
    val voice: VoiceProfile,
    val bookId: Long?,
    val audio: SynthesizedAudio,
    val playbackSpeed: Float,
    val revision: Long,
)

private data class CachedAudioKey(
    val clauses: List<SpeechClause>,
    val language: String,
    val voice: VoiceProfile,
    val pairIndex: Int? = null,
)

internal class SpeechRenderer(
    private val session: TtsSynthesisSession,
    private val isStopped: () -> Boolean,
    private val emptyAudioMessage: () -> String,
) {
    private val mutex = Mutex()
    private val tera = session as? TeraNarrationSession
    // 16 MiB of float PCM, also bound the number of short cached phrases.
    private val audioCache = LinkedHashMap<CachedAudioKey, SynthesizedAudio>(8, 0.75f, true)
    private val unsplittable = LinkedHashSet<CachedAudioKey>()

    private fun cacheAudio(key: CachedAudioKey, audio: SynthesizedAudio) {
        val maxSamples = 16 * 1024 * 1024 / Float.SIZE_BYTES
        if (audio.samples.size > maxSamples) return
        audioCache[key] = audio
        var size = audioCache.values.sumOf { it.samples.size }
        val oldest = audioCache.values.iterator()
        while (audioCache.size > 6 || size > maxSamples) {
            size -= oldest.next().samples.size
            oldest.remove()
        }
    }

    fun narrate(
        segments: Flow<TextSegment>,
        voices: VoiceAssignment,
        bookId: Long?,
        awaitReady: suspend () -> Unit,
    ): Flow<RenderedSpeech> = flow {
        val pending = ArrayList<TextSegment>(3)
        suspend fun flush(drain: Boolean = true) {
            while (pending.isNotEmpty()) {
                awaitReady()
                val first = pending.first()
                val voice = voices.voiceFor(first.role)
                val profile = tera?.let { NarrationProfile.forVoice(voice) }
                val group = when {
                    pending.size < 2 || profile == null -> null
                    profile == NarrationProfile.ELENA && first.continuesProse ->
                        renderProse(pending, voice, bookId)
                    profile.canJoin(first, pending[1]) ->
                        renderPair(first, pending[1], voice, profile, bookId)?.toList()
                    else -> null
                }
                if (group == null) {
                    render(first, voice, bookId)?.let { emit(it) }
                    pending.removeAt(0)
                } else {
                    group.forEach { emit(it) }
                    pending.subList(0, group.size).clear()
                }
                if (!drain) break
            }
        }
        segments.collect { segment ->
            val profile = tera?.let { NarrationProfile.forVoice(voices.voiceFor(segment.role)) }
            val previous = pending.lastOrNull()
            if (previous != null && !previous.canContinueWith(segment, profile)) {
                flush()
            }
            pending.add(segment)
            val prose = profile == NarrationProfile.ELENA && segment.continuesProse
            if (pending.size == 3 || !prose && (pending.size == 2 || profile?.canStart(segment) != true)) {
                flush(drain = !prose && profile?.canStart(segment) != true)
            }
        }
        flush()
    }

    private fun TextSegment.canContinueWith(next: TextSegment, profile: NarrationProfile?): Boolean =
        if (profile == NarrationProfile.ELENA && continuesProse) {
            role == next.role && speakerName == next.speakerName && next.startOffset - endOffset in 1..8
        } else profile?.canJoin(this, next) == true

    private suspend fun renderProse(
        segments: List<TextSegment>, voice: VoiceProfile, bookId: Long?,
    ): List<RenderedSpeech>? = mutex.withLock {
        val narrator = tera ?: return@withLock null
        val job = currentCoroutineContext().job
        val cancelled = { isStopped() || !job.isActive }
        val revision = session.pronunciationRevision
        val speed = SpeechAudio.splitSpeed(voice.speed)
        val synthVoice = voice.copy(speed = speed.synthesisSpeed)
        val clauses = mutableListOf<SpeechClause>()
        var text = ""
        for (segment in segments) {
            if (cancelled()) throw CancellationException("Read aloud stopped")
            val normalized = SpeechTextNormalizer.normalize(segment.text)
            if (normalized.language != "ru" || normalized.text.any { it in 'a'..'z' || it in 'A'..'Z' }) break
            val clause = session.prepareClauses(segment, normalized, bookId, cancelled).singleOrNull() ?: break
            if (clauses.isNotEmpty()) {
                if (text.length + clause.text.length >= 174) break
                val duration = narrator.predictedSeconds("$text ${clause.text}", synthVoice)
                if (duration <= 0f || duration >= 12f || !duration.isFinite()) break
                text += " "
            }
            text += clause.text
            clauses.add(clause)
        }
        if (clauses.size < 2) return@withLock null
        val durations = clauses.map {
            if (cancelled()) throw CancellationException("Read aloud stopped")
            narrator.predictedSeconds(it.text, synthVoice)
        }
        if (durations.any { it <= 0f || !it.isFinite() }) return@withLock null
        if (cancelled()) throw CancellationException("Read aloud stopped")
        val audio = synthesize(listOf(SpeechClause(text, clauses.last().pauseAfterMs)), synthVoice, "ru", cancelled)
        val samples = audio.samples
        val spoken = samples.size - (clauses.last().pauseAfterMs / synthVoice.speed).toInt() * audio.sampleRate / 1000
        if (spoken < clauses.size * 3) return@withLock null
        var start = 0
        var elapsed = 0f
        clauses.indices.map { index ->
            elapsed += durations[index]
            val end = if (index == clauses.lastIndex) samples.size else {
                val expected = (spoken * (elapsed / durations.sum())).toInt()
                val radius = minOf(audio.sampleRate / 2, (spoken * minOf(durations[index], durations[index + 1]) / durations.sum() * .4f).toInt())
                val step = (audio.sampleRate / 100).coerceAtLeast(1)
                val low = maxOf(start + 3, expected - radius)
                val high = minOf(spoken - 3 * (clauses.lastIndex - index), expected + radius)
                if (low > high) return@withLock null
                (low..high step step).minBy { pos ->
                    var energy = 0f
                    for (i in maxOf(0, pos - step) until minOf(samples.size, pos + step)) energy += samples[i] * samples[i]
                    energy + .00001f * kotlin.math.abs(pos - expected) / step
                }
            }
            val part = audio.copy(samples = samples.copyOfRange(start, end))
            start = end
            RenderedSpeech(segments[index], voice, bookId, part.atTempo(speed.pcmSpeed, cancelled), speed.playbackSpeed, revision)
        }
    }

    private suspend fun renderPair(
        first: TextSegment, second: TextSegment, voice: VoiceProfile, profile: NarrationProfile, bookId: Long?,
    ): Pair<RenderedSpeech, RenderedSpeech>? = mutex.withLock {
        val narrator = tera ?: return@withLock null
        val job = currentCoroutineContext().job
        val cancelled = { isStopped() || !job.isActive }
        val revision = session.pronunciationRevision
        fun prepare(segment: TextSegment): SpeechClause? {
            if (cancelled()) throw CancellationException("Read aloud stopped")
            val normalized = SpeechTextNormalizer.normalize(segment.text)
            if (normalized.language != "ru" || normalized.text.any { it in 'a'..'z' || it in 'A'..'Z' }) return null
            return session.prepareClauses(segment, normalized, bookId, cancelled).singleOrNull()
        }
        val left = prepare(first) ?: return@withLock null
        val right = prepare(second) ?: return@withLock null
        val verse = first.linkToNext == SpeechLink.VERSE
        val lead = if (verse && left.text.lastOrNull()?.isLetter() == true) left.copy(text = left.text + ",") else left
        val text = lead.text + " " + right.text
        if (text.count { it != '+' } > profile.maxChars) return@withLock null
        val speed = SpeechAudio.splitSpeed(voice.speed)
        val synthVoice = voice.copy(speed = speed.synthesisSpeed)
        val firstKey = CachedAudioKey(listOf(lead, right), "ru", synthVoice, 0)
        if (firstKey in unsplittable) return@withLock null
        val secondKey = firstKey.copy(pairIndex = 1)
        var firstAudio = audioCache[firstKey]
        var secondAudio = audioCache[secondKey]
        if (firstAudio == null || secondAudio == null) {
            if (cancelled()) throw CancellationException("Read aloud stopped")
            val a = narrator.predictedSeconds(left.text, synthVoice)
            if (cancelled()) throw CancellationException("Read aloud stopped")
            val b = narrator.predictedSeconds(right.text, synthVoice)
            val fraction = a / (a + b)
            if (fraction !in 0.15f..0.85f || a + b !in 0.5f..10f) return@withLock null
            if (cancelled()) throw CancellationException("Read aloud stopped")
            val raw = narrator.synthesizePrepared(SpeechClause(text, right.pauseAfterMs), synthVoice, "ru", cancelled)
            if (cancelled()) throw CancellationException("Read aloud stopped")
            val boundary = NarrationPauses.find(raw.samples, raw.sampleRate, fraction, verse)
            if (boundary == null) {
                if (unsplittable.size >= 16) unsplittable.remove(unsplittable.first())
                unsplittable.add(firstKey)
                return@withLock null
            }
            val gain = SpeechAudio.loudnessGain(raw.samples)
            fun part(from: Int, to: Int, clause: SpeechClause): SynthesizedAudio {
                val pcm = SpeechAudio.prepareClause(raw.samples.copyOfRange(from, to), raw.sampleRate,
                    (clause.pauseAfterMs / synthVoice.speed).toInt(), clause.text, profile, gain)
                return SynthesizedAudio(pcm, raw.sampleRate)
            }
            firstAudio = part(0, boundary.leftEnd, left)
            secondAudio = part(boundary.rightStart, raw.samples.size, right)
            if (firstAudio.samples.isEmpty() || secondAudio.samples.isEmpty()) return@withLock null
            cacheAudio(firstKey, firstAudio)
            cacheAudio(secondKey, secondAudio)
        }
        fun result(segment: TextSegment, audio: SynthesizedAudio) =
            RenderedSpeech(segment, voice, bookId, audio.atTempo(speed.pcmSpeed, cancelled), speed.playbackSpeed, revision)
        result(first, firstAudio) to result(second, secondAudio)
    }

    private fun SynthesizedAudio.atTempo(speed: Float, cancelled: () -> Boolean) =
        if (speed == 1f) this else copy(samples = SpeechTempo.compress(samples, sampleRate, speed, cancelled))

    suspend fun render(segment: TextSegment, voice: VoiceProfile, bookId: Long?): RenderedSpeech? = mutex.withLock {
        val job = currentCoroutineContext().job
        val isCancelled = { isStopped() || !job.isActive }
        if (isCancelled()) throw CancellationException("Read aloud stopped")
        val normalized = SpeechTextNormalizer.normalize(segment.text)
        if (normalized.text.none(Char::isLetterOrDigit)) return null
        val revision = session.pronunciationRevision
        val clauses = session.prepareClauses(segment, normalized, bookId, isCancelled)
        if (isCancelled()) throw CancellationException("Read aloud stopped")
        if (clauses.isEmpty()) return null
        val speed = SpeechAudio.splitSpeed(voice.speed)
        val synthVoice = voice.copy(speed = speed.synthesisSpeed)
        val key = CachedAudioKey(clauses, normalized.language, synthVoice)
        val original = audioCache[key] ?: synthesize(clauses, synthVoice, normalized.language, isCancelled)
            .also { cacheAudio(key, it) }
        val audio = original.atTempo(speed.pcmSpeed, isCancelled)
        RenderedSpeech(segment, voice, bookId, audio, speed.playbackSpeed, revision)
    }

    suspend fun current(queued: RenderedSpeech): RenderedSpeech? {
        var next = queued
        while (next.revision != session.pronunciationRevision) {
            next = render(next.segment, next.voice, next.bookId) ?: return null
        }
        return next
    }

    private fun synthesize(
        clauses: List<SpeechClause>,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio {
        var sampleRate = 0
        val renderedChunks = ArrayList<FloatArray>(clauses.size)
        for (clause in clauses) {
            val audio = session.synthesizePrepared(
                clause = clause,
                voice = voice,
                language = language,
                isCancelled = isCancelled,
            )
            if (isCancelled()) throw CancellationException("Read aloud stopped")
            if (audio.samples.isNotEmpty()) {
                val scaledPause = (clause.pauseAfterMs / voice.speed).toInt()
                val trimmed = SpeechAudio.prepareClause(
                    samples = audio.samples,
                    rate = audio.sampleRate,
                    pauseMs = scaledPause,
                    text = clause.text,
                    profile = if (tera != null && language == "ru") NarrationProfile.forVoice(voice) else null,
                )
                if (trimmed.isEmpty()) continue
                sampleRate = audio.sampleRate
                renderedChunks += trimmed
            }
        }
        check(renderedChunks.isNotEmpty() && sampleRate > 0) {
            emptyAudioMessage()
        }
        val combined = if (renderedChunks.size == 1) {
            renderedChunks[0]
        } else {
            val total = renderedChunks.sumOf { it.size }
            FloatArray(total).also { out ->
                var pos = 0
                for (chunk in renderedChunks) {
                    chunk.copyInto(out, pos)
                    pos += chunk.size
                }
            }
        }
        return SynthesizedAudio(combined, sampleRate)
    }

    fun release() = session.release()
}
