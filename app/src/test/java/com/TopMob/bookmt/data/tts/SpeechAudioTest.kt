package com.TopMob.bookmt.data.tts

import org.junit.Assert.*
import org.junit.Test

class SpeechAudioTest {
    @Test fun removesBoundarySilenceAndAddsRequestedPauseWithoutClippingSpeech() {
        val samples = FloatArray(1000) + FloatArray(500) { .2f } + FloatArray(2000)
        val output = SpeechAudio.trimAndPad(samples, 1000, 300)
        assertEquals(500, output.count { it == .2f })
        assertTrue(output.size < samples.size)
        assertTrue(output.takeLast(300).all { it == 0f })
        assertEquals(40 + 500 + 70 + 300, output.size)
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

        val clamped = SpeechAudio.splitSpeed(5.0f)
        assertEquals(1.25f, clamped.synthesisSpeed, 0.001f)
        assertEquals(2.0f, clamped.playbackSpeed, 0.001f)
    }
}
