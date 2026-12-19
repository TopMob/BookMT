package com.TopMob.bookmt.data.tts

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class SpeechAudioTest {
    @Test fun breathIsReducedOnlyAfterVoicingInAliceWithoutChangingTheInputOrTiming() {
        val rate = 44_100
        val vowel = FloatArray(rate / 2) { .2f * sin(2 * PI * it * 250 / rate).toFloat() }
        val random = Random(23)
        val tail = FloatArray(rate / 10) { (random.nextFloat() - .5f) * .06f }
        val raw = vowel + tail
        val copy = raw.copyOf()
        fun render(text: String, profile: NarrationProfile) =
            SpeechAudio.prepareClause(raw, rate, 0, text, profile, 1f)
        val clean = render("Река.", NarrationProfile.ALICE)
        assertArrayEquals(copy, raw, 0f)
        assertEquals(raw.size, clean.size)
        val other = render("Река.", NarrationProfile.ELENA)
        assertArrayEquals(other, render("Лес.", NarrationProfile.ALICE), 0f)
        assertArrayEquals(other, render("Кот.", NarrationProfile.ALICE), 0f)
        assertArrayEquals(other.copyOf(vowel.size), clean.copyOf(vowel.size), 0f)
        val last = raw.size - rate / 50
        assertEquals(other[last] * .14f, clean[last], .00001f)
        assertArrayEquals(SpeechAudio.prepareClause(vowel, rate, 0, "Река."),
            SpeechAudio.prepareClause(vowel, rate, 0, "Река.", NarrationProfile.ALICE), 0f)
    }

    @Test fun protectsStopsAndRemovesAnIsolatedBurstAfterASonorant() {
        val audio = FloatArray(500) { .2f } + FloatArray(60) + FloatArray(30) { .15f } + FloatArray(70)
        fun render(text: String, profile: NarrationProfile?) =
            SpeechAudio.prepareClause(audio, 1000, 0, text, profile)
        assertTrue(render("Спал.", NarrationProfile.ALICE).drop(500).all { it == 0f })
        assertTrue(render("Спал.", null).drop(500).any { it > .01f })
        assertTrue(render("Свет.", NarrationProfile.ALICE).drop(500).any { it > .01f })
    }

    @Test fun removesBoundarySilenceAndAddsRequestedPauseWithoutClippingSpeech() {
        val samples = FloatArray(1000) + FloatArray(500) { .2f } + FloatArray(2000)
        val output = SpeechAudio.prepareClause(samples, 1000, 300, "Свет")
        assertEquals(500, output.count { it > .1f })
        assertTrue(output.size < samples.size)
        assertEquals(500 + 300, output.size)
        val next = SpeechAudio.prepareClause(FloatArray(500) { .2f }, 1000, 300, "День")
        val gap = output.size - output.indexOfLast { it != 0f } - 1 + next.indexOfFirst { it != 0f }
        assertTrue(gap in 300..305)
        assertEquals(500, SpeechAudio.prepareClause(FloatArray(500) { .2f }, 1000, 0, "День").size)
    }

    @Test fun shortPausesKeepQuietSpeechAndIgnoreIsolatedVowelTailClicks() {
        val onset = FloatArray(50) { .001f }
        val ending = FloatArray(80) { .001f }
        val samples = onset + FloatArray(500) { .5f } + ending
        val speech = SpeechAudio.prepareClause(samples, 1000, 0, "Огни.")
        assertEquals(610, speech.size)
        assertTrue(speech[10] > 0 && speech[speech.lastIndex - 10] > 0)
        val click = samples + FloatArray(120) + FloatArray(10) { .15f }
        val cleaned = SpeechAudio.prepareClause(click, 1000, 0, "Огни!»")
        assertArrayEquals(speech, cleaned, .00001f)
        assertTrue(SpeechAudio.prepareClause(click, 1000, 0, "Свет.").size > speech.size)
        assertTrue(SpeechAudio.prepareClause(FloatArray(500), 1000, 300, "Тишина").isEmpty())
    }

    @Test fun splitsCommasColonsAndInlineSentencesWithDistinctPauses() {
        val clauses = splitIntoSpeechClauses(
            text = "То и дело долетали команды Амдира, холм, на который поднялся Денетор с лучниками и копейщиками, озарялся кольцом огня.",
            finalPauseMs = 320,
        )
        assertEquals(
            listOf(
                SpeechClause("То и дело долетали команды Амдира,", 190),
                SpeechClause("холм,", 140),
                SpeechClause("на который поднялся Денетор с лучниками и копейщиками,", 190),
                SpeechClause("озарялся кольцом огня.", 320),
            ),
            clauses,
        )

        val colonClauses = splitIntoSpeechClauses(
            text = "Стало темно: огненную завесу быстро затоптали, вперёд рванули волколаки.",
            finalPauseMs = 650,
        )
        assertEquals(
            listOf(
                SpeechClause("Стало темно:", 260),
                SpeechClause("огненную завесу быстро затоптали,", 190),
                SpeechClause("вперёд рванули волколаки.", 650),
            ),
            colonClauses,
        )
    }

    @Test fun splitsSpeedAcrossPlaybackAndSynthesisWithoutOverCompressingModel() {
        val slow = SpeechAudio.splitSpeed(0.75f)
        assertEquals(1.0f, slow.synthesisSpeed, 0.001f)
        assertEquals(0.75f, slow.playbackSpeed, 0.001f)

        val normal = SpeechAudio.splitSpeed(1.0f)
        assertEquals(1.0f, normal.synthesisSpeed, 0.001f)
        assertEquals(1.0f, normal.playbackSpeed, 0.001f)

        val mediumFast = SpeechAudio.splitSpeed(1.5f)
        assertEquals(1.0f, mediumFast.synthesisSpeed, 0.001f)
        assertEquals(1.5f, mediumFast.playbackSpeed, 0.001f)

        val doubleFast = SpeechAudio.splitSpeed(2.0f)
        assertEquals(1.0f, doubleFast.synthesisSpeed, 0.001f)
        assertEquals(2.0f, doubleFast.playbackSpeed, 0.001f)

        val maxFast = SpeechAudio.splitSpeed(2.5f)
        assertEquals(1.25f, maxFast.synthesisSpeed, 0.001f)
        assertEquals(2.0f, maxFast.playbackSpeed, 0.001f)

        val invalid = SpeechAudio.splitSpeed(Float.NaN)
        assertEquals(1.0f, invalid.synthesisSpeed, 0.001f)
        assertEquals(1.0f, invalid.playbackSpeed, 0.001f)

        val clamped = SpeechAudio.splitSpeed(10.0f)
        assertEquals(1f, clamped.synthesisSpeed, 0.001f)
        assertEquals(1f, clamped.playbackSpeed, 0.001f)
        assertEquals(3f, clamped.pcmSpeed, 0.001f)
        assertEquals(SpeechAudio.splitSpeed(3f), clamped)
        for (step in 15..60) {
            val requested = step / 20f
            val speed = SpeechAudio.splitSpeed(requested)
            if (requested > 2.5f) assertEquals(SpeechSpeedSplit(1f, 1f, requested), speed)
            assertTrue(speed.synthesisSpeed <= 1.25f && speed.playbackSpeed <= 2f)
            assertEquals(requested, speed.synthesisSpeed * speed.playbackSpeed * speed.pcmSpeed, 0.0001f)
        }
    }
}
