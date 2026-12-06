package com.TopMob.bookmt.data.tts

import kotlin.math.sqrt

internal data class SpeechSpeedSplit(
    val synthesisSpeed: Float,
    val playbackSpeed: Float,
)

/** Removes model-generated boundary silence; speech inside the phrase is never time-stretched. */
internal object SpeechAudio {
    /**
     * Splits requested reading speed into neural synthesis speed and `AudioTrack` playback speed.
     *
     * Android `AudioTrack` Sonic time-stretching safely supports `0.5×..2.0×` with preserved pitch.
     * Across `0.75×..2.0×`, neural synthesis stays at `1.0×` so models never clip sentence endings.
     * Above `2.0×` (up to `2.5×`), `AudioTrack` runs at `2.0×` and synthesis applies only a mild
     * `<= 1.25×` speedup.
     */
    fun splitSpeed(requestedSpeed: Float): SpeechSpeedSplit {
        val total = requestedSpeed.takeIf { it.isFinite() }
            ?.coerceIn(0.5f, com.TopMob.bookmt.domain.model.ReaderSettings.MAX_TTS_SPEED)
            ?: 1f
        val playback = total.coerceIn(0.5f, MAX_PLAYBACK_SPEED)
        val synthesis = (total / playback).coerceIn(0.5f, MAX_SYNTHESIS_SPEED)
        return SpeechSpeedSplit(synthesisSpeed = synthesis, playbackSpeed = playback)
    }
    fun trimAndPad(samples: FloatArray, rate: Int, pauseMs: Int): FloatArray {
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
        var to = samples.size
        while (to - window > from && !audible(to - window)) to -= window
        // Retain quiet onsets and endings instead of cutting exactly at the threshold.
        from = maxOf(0, from - rate * 40 / 1000)
        to = minOf(samples.size, to + rate * 70 / 1000)
        if (to <= from || peak < .0005f) {
            val silence = rate.toLong() * pauseMs.coerceIn(0, 3000) / 1000
            return FloatArray(samples.size + silence.toInt()).also { samples.copyInto(it, 0, 0, samples.size) }
        }
        val silence = rate.toLong() * pauseMs.coerceIn(0, 3000) / 1000
        val speechLength = to - from
        val result = FloatArray(speechLength + silence.toInt())
        samples.copyInto(result, 0, from, to)
        // Soft 5ms edge ramp prevents clicks/pops between concatenated utterances.
        val fadeSamples = minOf(rate * 5 / 1000, speechLength / 4)
        for (i in 0 until fadeSamples) {
            val gain = i.toFloat() / fadeSamples
            result[i] *= gain
            result[speechLength - 1 - i] *= gain
        }
        return result
    }

    /** Equalizes perceived volume across different speaker styles while avoiding clipping. */
    fun normalizeLoudness(buffer: FloatArray, speechLength: Int = buffer.size) {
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
