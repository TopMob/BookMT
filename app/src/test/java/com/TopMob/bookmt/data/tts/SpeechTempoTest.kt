package com.TopMob.bookmt.data.tts

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

class SpeechTempoTest {
    @Test fun fasterSpeechPreservesToneAndIncludesBothEndsAtDifferentSampleRates() {
        for (rate in listOf(16_000, 22_050, 44_100)) {
            for (frequency in listOf(110, 220, 310)) {
                val samples = FloatArray(2 * rate) { (0.7 * sin(2 * PI * frequency * it / rate)).toFloat() }
                for (speed in listOf(2.55f, 2.75f, 2.95f, 3f)) {
                    val audio = SpeechTempo.compress(samples, rate, speed) { false }
                    assertEquals(ceil(samples.size.toDouble() / speed).toInt(), audio.size)
                    assertTrue(audio.size * 3 >= samples.size)
                    assertTrue(audio.all { it.isFinite() && abs(it) <= .701f })
                    val crossings = (1..audio.lastIndex).count { audio[it - 1] <= 0f && audio[it] > 0f }
                    assertEquals(frequency.toDouble(), crossings.toDouble() * rate / audio.size, 3.0)
                }
            }
        }
    }

    @Test fun retainsShortOnsetsAndEndingsAroundCompressedSilence() {
        val signal = FloatArray(400) { .5f } + FloatArray(2400) + FloatArray(400) { -.5f }
        val audio = SpeechTempo.compress(signal, 16_000, 3f) { false }
        assertEquals(1067, audio.size)
        assertTrue(audio.take(80).all { it > .49f })
        assertTrue(audio.slice(180..880).all { it == 0f })
        assertTrue(audio.takeLast(80).all { it < -.49f })
        for (length in 0..200) {
            val short = SpeechTempo.compress(FloatArray(length) { 0.3f }, 44_100, 3f) { false }
            assertEquals((length + 2) / 3, short.size)
            assertTrue(short.all { abs(it - 0.3f) < 0.0001f })
        }
    }

    @Test fun rejectsCompressionBeyondTripleSpeed() {
        assertThrows(IllegalArgumentException::class.java) {
            SpeechTempo.compress(FloatArray(400), 16_000, 3.05f) { false }
        }
    }

    @Test fun cancellationInterruptsCompression() {
        var calls = 0
        assertThrows(CancellationException::class.java) {
            SpeechTempo.compress(FloatArray(44_100), 44_100, 3f) { ++calls == 5 }
        }
    }
}
