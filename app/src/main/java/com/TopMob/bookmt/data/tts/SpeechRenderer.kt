package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.model.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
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
)

internal class SpeechRenderer(
    private val session: TtsSynthesisSession,
    private val isStopped: () -> Boolean,
    private val emptyAudioMessage: () -> String,
) {
    private val mutex = Mutex()
    // 16 MiB of float PCM, also bound the number of short cached phrases.
    private val audioCache = LinkedHashMap<CachedAudioKey, SynthesizedAudio>(8, 0.75f, true)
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
        val audio = if (speed.pcmSpeed == 1f) original else original.copy(
            samples = SpeechTempo.compress(original.samples, original.sampleRate, speed.pcmSpeed, isCancelled),
        )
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
