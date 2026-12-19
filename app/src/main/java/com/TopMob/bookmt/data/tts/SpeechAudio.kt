package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.ReaderSettings
import kotlin.math.sqrt

internal data class SpeechSpeedSplit(
    val synthesisSpeed: Float,
    val playbackSpeed: Float,
    val pcmSpeed: Float = 1f,
)

internal object SpeechAudio {
    fun splitSpeed(requestedSpeed: Float): SpeechSpeedSplit {
        val total = requestedSpeed.takeIf { it.isFinite() }
            ?.coerceIn(ReaderSettings.MIN_TTS_SPEED, ReaderSettings.MAX_TTS_SPEED)
            ?: 1f
        if (total > MAX_SYNTHESIS_SPEED * MAX_PLAYBACK_SPEED) {
            return SpeechSpeedSplit(synthesisSpeed = 1f, playbackSpeed = 1f, pcmSpeed = total)
        }
        val playback = minOf(total, MAX_PLAYBACK_SPEED)
        return SpeechSpeedSplit(total / playback, playback)
    }

    fun prepareClause(samples: FloatArray, rate: Int, pauseMs: Int, text: String): FloatArray {
        if (samples.isEmpty() || rate <= 0) return samples
        val window = (rate / 100).coerceAtLeast(1)
        val peak = samples.maxOf { kotlin.math.abs(it) }
        val threshold = (peak * .006f).coerceIn(.0005f, .003f)
        fun audible(start: Int): Boolean {
            var sum = 0.0
            val end = minOf(start + window, samples.size)
            for (i in start until end) sum += samples[i].toDouble() * samples[i]
            return sqrt(sum / (end - start).coerceAtLeast(1)) >= threshold
        }
        var from = 0
        while (from + window < samples.size && !audible(from)) from += window
        if (!audible(from)) return FloatArray(0)
        var to = samples.size
        val lastLetter = text.lastOrNull(Char::isLetterOrDigit)?.lowercaseChar()
        if (lastLetter != null && lastLetter in "аеёиоуыэюя" && to - from > 20 * window &&
            (3..12).none { audible(to - it * window) }) {
            to -= 2 * window
        }
        while (to - window > from && !audible(to - window)) to -= window
        val target = (rate.toLong() * pauseMs.coerceIn(0, 3000) / 1000).toInt()
        val lead = minOf(rate * 40 / 1000, maxOf(from, target))
        val tail = minOf(samples.size - to, rate * 70 / 1000)
        val result = FloatArray(to - from + maxOf(target, lead + tail))
        val start = maxOf(0, lead - from)
        val end = lead + to - from + tail
        samples.copyInto(result, start, maxOf(0, from - lead), to + tail)
        val fadeSamples = minOf(rate * 5 / 1000, (end - start) / 4)
        for (i in 0 until fadeSamples) {
            val gain = i.toFloat() / fadeSamples
            result[start + i] *= gain
            result[end - 1 - i] *= gain
        }
        normalizeLoudness(result, end)
        return result
    }

    /** Equalizes perceived volume across different speaker styles while avoiding clipping. */
    private fun normalizeLoudness(buffer: FloatArray, speechLength: Int) {
        if (speechLength <= 0) return
        var sumSq = 0.0
        var speechPeak = 0f
        for (i in 0 until speechLength) {
            val s = buffer[i]
            sumSq += s.toDouble() * s
            val abs = kotlin.math.abs(s)
            if (abs > speechPeak) speechPeak = abs
        }
        val rms = sqrt(sumSq / speechLength).toFloat()
        if (rms < 0.002f || speechPeak < 0.005f) return

        val desiredGain = (TARGET_RMS / rms).coerceIn(MIN_GAIN, MAX_GAIN)
        val maxSafeGain = PEAK_CEILING / speechPeak
        val gain = minOf(desiredGain, maxSafeGain)
        if (kotlin.math.abs(gain - 1f) < 0.03f) return

        for (i in 0 until speechLength) {
            buffer[i] *= gain
        }
    }

    private const val TARGET_RMS = 0.13f
    private const val PEAK_CEILING = 0.92f
    private const val MIN_GAIN = 0.45f
    private const val MAX_GAIN = 2.4f
    const val MAX_PLAYBACK_SPEED = 2.0f
    const val MAX_SYNTHESIS_SPEED = 1.25f
}
