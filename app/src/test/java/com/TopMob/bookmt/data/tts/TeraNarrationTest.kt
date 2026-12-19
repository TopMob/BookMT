package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TeraNarrationTest {
    private val first = TextSegment("Снег перестал.", SpeakerRole.NARRATOR, 10,
        pauseAfterMs = 220, linkToNext = SpeechLink.SENTENCE)
    private val second = TextSegment("Стало тихо.", SpeakerRole.NARRATOR, first.endOffset + 1, pauseAfterMs = 550)
    private val voice = VoiceProfile("f2", "Елена", "ru_f2", "")
    private val session = Session()
    private val renderer = SpeechRenderer(session, { session.stopped }) { "Empty PCM" }

    private suspend fun read(
        left: TextSegment = first, right: TextSegment = second, narrator: VoiceProfile = voice,
    ) = renderer.narrate(listOf(left, right).asFlow(), VoiceAssignment(narrator), 7L) {}.toList()

    @Test fun elenaKeepsNaturalPausesAndAllThreePositions() = runTest {
        val left = first.copy(text = "Снег перестал…", continuesProse = true)
        val middle = second.copy(text = "Кто там?", continuesProse = true, pauseAfterMs = 220)
        val end = second.copy(startOffset = middle.endOffset + 1)
        val input = listOf(left, middle, end)
        val result = renderer.narrate(input.asFlow(), VoiceAssignment(voice), 7L) {}.toList()
        assertEquals(input, result.map { it.segment })
        assertEquals(listOf("Снег перестал… Кто там? Стало тихо."), session.spoken)
        val text = session.spoken.single()
        val raw = session.synthesize(text, voice, "ru") { false }
        val expected = SpeechAudio.prepareClause(raw.samples, raw.sampleRate, 550, text, NarrationProfile.ELENA)
        assertArrayEquals(expected, result.flatMap { it.audio.samples.asList() }.toFloatArray(), 0f)
    }

    @Test fun oneUtteranceKeepsTwoPositionsSharedGainPausesAndSpeedCache() = runTest {
        val normal = read()
        assertEquals(listOf("Снег перестал. Стало тихо."), session.spoken)
        assertSame(first, normal.first().segment)
        assertSame(second, normal.last().segment)
        assertEquals(7L, normal.last().bookId)
        val a = normal.first().audio.samples
        val b = normal.last().audio.samples
        assertEquals(7200 + 3520, a.size)
        assertEquals(7200 + 8800, b.size)
        assertEquals(-2 * a[1500], b[1500], .0001f)
        assertTrue(a.takeLast(2500).all { it == 0f })
        assertTrue(b.takeLast(7000).all { it == 0f })
        val fast = read(narrator = voice.copy(speed = 3f))
        assertEquals(1, session.spoken.size)
        assertEquals((a.size + 2) / 3, fast[0].audio.samples.size)
        assertEquals((b.size + 2) / 3, fast[1].audio.samples.size)
        assertSame(normal[0].audio, read()[0].audio)
        assertNotSame(normal[1].audio, renderer.render(second, voice, 7L)!!.audio)
        session.pronunciationRevision++
        val changed = renderer.current(normal[0])!!
        assertSame(first, changed.segment)
        assertEquals(1L, changed.revision)
        assertEquals("Снег перестал.", session.spoken.last())
    }

    @Test fun noPauseOrAmbiguousPauseFallsBackWithoutRepeatedJointSynthesis() = runTest {
        session.pause = false
        repeat(2) { assertEquals(listOf(first, second), read().map { it.segment }) }
        assertEquals(listOf("Снег перестал. Стало тихо.", first.text, second.text), session.spoken)
        val pcm = FloatArray(32_000) { .1f }
        pcm.fill(0f, 11520, 14400)
        pcm.fill(0f, 17600, 20480)
        assertNull(NarrationPauses.find(pcm, 16000, .5f, false))
        pcm.fill(.1f, 17600, 20480)
        assertEquals(NarrationBoundary(12160, 13760), NarrationPauses.find(pcm, 16000, .5f, false))
        assertNull(NarrationPauses.find(pcm, 16000, .75f, false))
    }

    @Test fun verseGetsOneBreakAndKeepsOriginalText() = runTest {
        val line = first.copy(text = "И до зари", linkToNext = SpeechLink.VERSE)
        val next = second.copy(text = "Молчит река.", startOffset = line.endOffset + 1)
        assertEquals(listOf(line, next), read(line, next).map { it.segment })
        assertEquals(listOf("И до зари, Молчит река."), session.spoken)
    }

    @Test fun noJointSynthesisForOtherRolesLanguagesOrEmphaticSpeech() = runTest {
        for (next in listOf(second.copy(role = SpeakerRole.MALE_CHARACTER), second.copy(speakerName = "Анна"),
            second.copy(text = "Кто там?"), second.copy(text = "— Да."), second.copy(text = "The end."),
            second.copy(text = "Здесь " + "тихо ".repeat(24)))) {
            assertEquals(listOf(first, next), read(right = next).map { it.segment })
        }
        read(narrator = voice.copy(modelAssetPath = "imported"))
        read(left = first.copy(linkToNext = SpeechLink.NONE))
        assertEquals(0, session.predictions)
    }

    @Test fun cancellationDuringPredictionStopsBeforeNextModelCall() = runTest {
        session.cancelPrediction = true
        try {
            read()
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, session.predictions)
            assertTrue(session.spoken.isEmpty())
        }
    }

    @Test fun individualPacingPreservesQuestionsShortLinesAndPunctuation() {
        val text = "Вдалеке за деревьями зажигались первые огни"
        val profiles = DefaultVoices.allBundled.map { NarrationProfile.forVoice(it)!! }
        assertEquals(4, profiles.map { it.durationScale(text) }.distinct().size)
        for (profile in profiles) {
            assertEquals(1f, profile.durationScale("Вечер."), 0f)
            assertEquals(1f, profile.durationScale("$text?"), 0f)
            assertEquals(1f, profile.durationScale("$text, и мы спешили."), 0f)
        }
    }

    @Test fun selectedStylesKeepTheirDurationCalibrationAcrossPunctuationAndSpeed() {
        val indexer = TeraUnicodeIndexer(IntArray(65_536) { it })
        fun prepared(text: String) = TeraTtsTextPrep.prepare(text, "ru", indexer)!!.russianText!!
        val end = prepared("Я столько лет ждала этой встречи…")
        assertEquals(prepared("Я столько лет ждала этой встречи..."), end)
        assertNull(TeraTtsTextPrep.prepare("Wait...", "en", indexer)!!.russianText)

        fun checkVoice(voice: VoiceProfile, style: String?, scale: Float, prose: Float, ending: Float = 1f) {
            val profile = NarrationProfile.forVoice(voice)!!
            assertEquals(style, profile.style)
            assertEquals(scale, profile.synthesisScale("Вечер.", 1f), 0f)
            assertEquals(scale, profile.synthesisScale(prepared("Я… я подожду."), 1f), 0f)
            assertEquals(scale, profile.synthesisScale(prepared("Правда?.."), 1f), 0f)
            assertEquals(ending * scale, profile.synthesisScale(end, 1f), 0f)
            val long = "Вдалеке за деревьями зажигались первые огни."
            assertEquals(prose / 1.25f * scale, profile.synthesisScale(long, 1.25f), 0f)
        }
        checkVoice(DefaultVoices.female, "f115", .98397f, 1f)
        checkVoice(DefaultVoices.femaleDialogue, "f2ext3", .92210f, 1.03f, 1.035f)
        checkVoice(DefaultVoices.male, null, 1f, 1.05f)
        checkVoice(DefaultVoices.maleDialogue, "m512", 1.09345f, .98f)
    }

    private class Session : TeraNarrationSession {
        val spoken = mutableListOf<String>()
        override var pronunciationRevision = 0L
        var predictions = 0
        var cancelPrediction = false
        var stopped = false
        var pause = true

        override fun predictedSeconds(text: String, voice: VoiceProfile): Float {
            predictions++
            stopped = cancelPrediction
            return .6f
        }

        override fun synthesize(
            text: String, voice: VoiceProfile, language: String, isCancelled: () -> Boolean,
        ): SynthesizedAudio {
            spoken += text
            val samples = FloatArray(7200) { .1f } + FloatArray(4800) { if (pause) 0f else .1f } +
                FloatArray(7200) { -.2f }
            return SynthesizedAudio(samples, 16_000)
        }

        override fun release() = Unit
    }
}
