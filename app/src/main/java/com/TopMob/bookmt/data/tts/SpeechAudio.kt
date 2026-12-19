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

    fun prepareClause(
        samples: FloatArray, rate: Int, pauseMs: Int, text: String,
        profile: NarrationProfile? = null, sharedGain: Float? = null,
    ): FloatArray {
        if (samples.isEmpty() || rate <= 0) return samples
        val window = (rate / 100).coerceAtLeast(1)
        val peak = samples.maxOf { kotlin.math.abs(it) }
        val threshold = (peak * .006f).coerceIn(.0005f, .003f)
        fun rms(start: Int): Double {
            var sum = 0.0
            val end = minOf(start + window, samples.size)
            for (i in start until end) sum += samples[i].toDouble() * samples[i]
            return sqrt(sum / (end - start).coerceAtLeast(1))
        }
        fun audible(start: Int) = rms(start) >= threshold
        var from = 0
        while (from + window < samples.size && !audible(from)) from += window
        if (!audible(from)) return FloatArray(0)
        var to = samples.size
        var tailLimit = to
        val lastLetter = text.lastOrNull(Char::isLetterOrDigit)?.lowercaseChar()
        val vowel = lastLetter != null && lastLetter in "аеёиоуыэюя"
        val sonorant = profile != null && lastLetter != null && lastLetter in "лмнрй"
        if ((vowel || sonorant) && to - from > 20 * window) {
            if (profile != null) {
                while (to - window > from && !audible(to - window)) to -= window
                if (to - from > 12 * window && (1..3).any { rms(to - it * window) > peak * .04f } &&
                    (4..8).all { rms(to - it * window) < peak * .008f }) {
                    to -= 3 * window
                    tailLimit = to
                }
            }
            if (to - from > 12 * window && (3..12).none { audible(to - it * window) }) to -= 2 * window
        }
        while (to - window > from && !audible(to - window)) to -= window
        val target = (rate.toLong() * pauseMs.coerceIn(0, 3000) / 1000).toInt()
        val lead = minOf(rate * 40 / 1000, maxOf(from, target))
        val tail = minOf(tailLimit - to, rate * 70 / 1000)
        val result = FloatArray(to - from + maxOf(target, lead + tail))
        val start = maxOf(0, lead - from)
        val end = lead + to - from + tail
        samples.copyInto(result, start, maxOf(0, from - lead), to + tail)
        if (profile == NarrationProfile.ALICE && (vowel || sonorant)) {
            softenBreath(result, lead + to - from, rate)
        }
        val fadeSamples = minOf(rate * 5 / 1000, (end - start) / 4)
        for (i in 0 until fadeSamples) {
            val gain = i.toFloat() / fadeSamples
            result[start + i] *= gain
            result[end - 1 - i] *= gain
        }
        val gain = sharedGain ?: loudnessGain(result, end)
        if (gain != 1f) for (i in 0 until end) result[i] *= gain
        return result
    }

    private fun softenBreath(samples: FloatArray, end: Int, rate: Int) {
        val frame = rate / 100
        if (frame < 80 || end < 10 * frame) return
        val stride = maxOf(1, rate / 9000)
        fun periodic(at: Int): Boolean {
            for (lag in rate / 440..rate / 145 step stride) {
                var energy = 0f
                var product = 0f
                var i = at - 2 * frame + lag
                while (i < at) {
                    val a = samples[i]
                    val b = samples[i - lag]
                    product += a * b
                    energy += a * a + b * b
                    i += stride
                }
                if (energy > .001f && 2 * product > .65f * energy) return true
            }
            return false
        }
        var voicedEnd = end
        val lower = maxOf(5 * frame, end - 24 * frame)
        while (voicedEnd >= lower && !(periodic(voicedEnd) && periodic(voicedEnd - frame))) {
            voicedEnd -= frame
        }
        if (voicedEnd < lower || end - voicedEnd < 4 * frame) return
        var vowelPeak = 0f
        for (i in voicedEnd - 5 * frame until voicedEnd) vowelPeak = maxOf(vowelPeak, kotlin.math.abs(samples[i]))
        for (i in voicedEnd until end) if (kotlin.math.abs(samples[i]) > vowelPeak) return
        val fade = 4 * frame
        for (i in voicedEnd until minOf(samples.size, end + 7 * frame)) {
            val blend = minOf(1f, (i - voicedEnd).toFloat() / fade)
            samples[i] *= 1f - .86f * blend * blend * (3f - 2f * blend)
        }
    }

    /** Equalizes perceived volume across different speaker styles while avoiding clipping. */
    fun loudnessGain(buffer: FloatArray, speechLength: Int = buffer.size): Float {
        if (speechLength <= 0) return 1f
        var sumSq = 0.0
        var speechPeak = 0f
        for (i in 0 until speechLength) {
            val s = buffer[i]
            sumSq += s.toDouble() * s
            val abs = kotlin.math.abs(s)
            if (abs > speechPeak) speechPeak = abs
        }
        val rms = sqrt(sumSq / speechLength).toFloat()
        if (rms < 0.002f || speechPeak < 0.005f) return 1f

        val desiredGain = (TARGET_RMS / rms).coerceIn(MIN_GAIN, MAX_GAIN)
        val maxSafeGain = PEAK_CEILING / speechPeak
        val gain = minOf(desiredGain, maxSafeGain)
        return if (kotlin.math.abs(gain - 1f) < 0.03f) 1f else gain
    }

    private const val TARGET_RMS = 0.13f
    private const val PEAK_CEILING = 0.92f
    private const val MIN_GAIN = 0.45f
    private const val MAX_GAIN = 2.4f
    const val MAX_PLAYBACK_SPEED = 2.0f
    const val MAX_SYNTHESIS_SPEED = 1.25f
}
