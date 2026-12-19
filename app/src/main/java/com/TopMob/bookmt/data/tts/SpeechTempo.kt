package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.ReaderSettings
import kotlinx.coroutines.CancellationException
import kotlin.math.ceil
import kotlin.math.roundToInt

internal object SpeechTempo {
    fun compress(samples: FloatArray, rate: Int, speed: Float, isCancelled: () -> Boolean): FloatArray {
        require(rate > 0 && speed in 2f..ReaderSettings.MAX_TTS_SPEED)
        if (samples.isEmpty()) return samples
        val output = FloatArray(ceil(samples.size.toDouble() / speed).toInt())
        val toSkip = samples.size - output.size
        val shortest = maxOf(1, rate / 400)
        val longest = maxOf(shortest, rate / 65)
        val stride = maxOf(1, rate / 4800)
        var skipped = 0
        var written = 0
        while (written < output.size) {
            if (isCancelled()) throw CancellationException("Read aloud stopped")
            val start = written + skipped
            val limit = minOf(longest, (samples.size - start) / 2)
            val period = if (limit < shortest || toSkip - skipped <= shortest) {
                toSkip - skipped
            } else {
                val coarse = bestPeriod(samples, start, shortest, limit, stride, stride)
                val refined = bestPeriod(samples, start, maxOf(shortest, coarse - stride),
                    minOf(limit, coarse + stride), 1, maxOf(1, stride / 2))
                minOf(refined, toSkip - skipped)
            }
            skipped += period
            val end = if (skipped == toSkip) output.size else (output.size * (skipped.toDouble() / toSkip)).roundToInt()
            val length = end - written
            for (i in 0 until length) {
                val mix = (i + 0.5f) / length
                output[written + i] = samples[start + i] * (1f - mix) + samples[start + period + i] * mix
            }
            written = end
        }
        return output
    }

    private fun bestPeriod(
        samples: FloatArray, start: Int, min: Int, max: Int, periodStep: Int, sampleStep: Int,
    ): Int {
        var best = min
        var lowestError = Float.POSITIVE_INFINITY
        for (period in min..max step periodStep) {
            var error = 0f
            var energy = 0f
            var i = start
            while (i < start + period) {
                val a = samples[i]
                val b = samples[i + period]
                error += (a - b) * (a - b)
                energy += a * a + b * b
                i += sampleStep
            }
            if (energy == 0f) return period
            val relativeError = error / energy
            if (relativeError < lowestError) {
                lowestError = relativeError
                best = period
            }
        }
        return best
    }
}
