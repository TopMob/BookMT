package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.model.VoiceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class SpeechRendererTest {
    private val indexer = TeraUnicodeIndexer(IntArray(65_536) { it })
    private val voice = VoiceProfile("f1", "Narrator", "ru_f1", "")
    private val segment = TextSegment("замок", SpeakerRole.NARRATOR, 120, pauseAfterMs = 320)

    private fun accent(rules: PronunciationOverrides? = null) = RuAccent(
        BinaryAccentTable(ByteBuffer.wrap("BMTA\u0000\u0000\u0000\u0000".toByteArray())),
        BinaryStringMap(ByteBuffer.wrap("BMTM\u0000\u0000\u0000\u0000".toByteArray())),
        overrides = rules,
    )

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun shortOpeningWaitsOnlyForNeededAudioAndKeepsEveryPhrase() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        suspend fun play(firstMs: Int, nextAtMs: Long?, speed: Float = 1f): List<Pair<Int, Long>> {
            val start = testScheduler.currentTime
            val observed = mutableListOf<Pair<Int, Long>>()
            val first = RenderedSpeech(segment, voice, 1, SynthesizedAudio(FloatArray(firstMs), 1000), speed, 0)
            flow {
                emit(first)
                if (nextAtMs != null) {
                    delay(nextAtMs)
                    emit(first.copy(segment = segment.copy(startOffset = 130)))
                }
            }.bufferForPlayback(dispatcher).collect {
                observed += it.segment.startOffset to (testScheduler.currentTime - start)
            }
            return observed
        }
        assertEquals(listOf(120 to 0L), play(500, null))
        assertEquals(listOf(120 to 400L, 130 to 400L), play(900, 400))
        assertEquals(listOf(120 to 1500L, 130 to 2600L), play(900, 2600))
        assertEquals(listOf(120 to 0L, 130 to 2000L), play(4000, 2000))
        assertEquals(listOf(120 to 1000L, 130 to 2000L), play(4000, 2000, 2f))
    }

    @Test fun contextChangesOnlyTargetPronunciationAndCacheEntry() = runTest {
        val session = RecordingSession(accent())
        val renderer = renderer(session)
        val original = renderer.render(segment, voice, 1)!!
        val door = segment.copy(contextBefore = "дверной")
        val changed = renderer.render(door, voice, 1)!!
        assertNotSame(original.audio, changed.audio)
        assertSame(door, changed.segment)
        assertSame(changed.audio, renderer.render(door, voice, 1)!!.audio)
        renderer.render(segment.copy(text = "Я плачу", contextAfter = "за билет"), voice, 1)
        assertEquals(listOf("замок", "зам+ок", "Я плач+у"), session.spoken)
    }

    @Test fun authorThenBookThenGlobalRulesTakePriorityOverContext() = runTest {
        val session = RecordingSession(accent(object : PronunciationOverrides {
            override val revision = 0L
            override fun lookup(bookId: Long?, word: String): String? = when (bookId) {
                1L -> "зам+ок"
                null -> "з+амок"
                else -> null
            }
        }))
        val renderer = renderer(session)
        val door = segment.copy(contextBefore = "дверной")
        renderer.render(door, voice, 1)
        val global = renderer.render(door, voice, 2)!!
        val explicit = renderer.render(door.copy(text = "за\u0301мок"), voice, 1)!!
        assertSame(global.audio, explicit.audio)
        assertEquals(listOf("зам+ок", "з+амок"), session.spoken)
    }

    @Test fun changedPronunciationRefreshesPrefetchedAudioAndTeraTokensButKeepsDurationAndVoice() = runTest {
        val provider = object : RussianPronunciation {
            override var revision = 0L
            override fun annotate(input: PronunciationInput) = if (revision == 0L) "з+амок" else "зам+ок"
        }
        val session = RecordingSession(provider)
        val renderer = renderer(session)
        val queued = renderer.render(segment, voice, 7)!!
        assertSame(queued, renderer.current(queued))
        provider.revision++
        val refreshed = renderer.current(queued)!!
        assertNotSame(queued.audio, refreshed.audio)
        assertSame(segment, refreshed.segment)
        assertEquals(7L, refreshed.bookId)
        assertEquals(voice, refreshed.voice)
        assertEquals(listOf("з+амок", "зам+ок"), session.spoken)
        val (first, second) = session.spoken.map { TeraTtsTextPrep.encode(it, "ru", indexer)!! }
        assertFalse(first.modelIds.contentEquals(second.modelIds))
        assertArrayEquals(first.durationIds, second.durationIds)
        val other = voice.copy(id = "m1", modelAssetPath = "ru_m1")
        assertNotSame(refreshed.audio, renderer.render(segment, other, 7)!!.audio)
        assertEquals(listOf(voice, voice, other), session.voices)
    }

    @Test fun expandedNumbersAreAnnotatedOnceBeforeSplittingAndEnglishBypassesRussianRules() = runTest {
        val inputs = mutableListOf<PronunciationInput>()
        val session = RecordingSession(RussianPronunciation { inputs += it; it.text })
        val long = segment.copy(text = "123456789 ".repeat(20))
        val renderer = renderer(session)
        val rendered = renderer.render(long, voice, 3)!!
        assertSame(long, rendered.segment)
        assertTrue(session.spoken.size > 1)
        assertEquals(SpeechTextNormalizer.normalize(long.text).text, session.spoken.joinToString(" "))
        assertEquals(long.pauseAfterMs, session.clauses.last().pauseAfterMs)
        assertTrue(session.clauses.dropLast(1).all { it.pauseAfterMs == 100 })
        renderer.render(segment.copy(text = "The castle"), voice, 3)
        assertEquals("The castle", session.spoken.last())
        assertEquals(3L, inputs.single().bookId)
    }

    @Test fun stopDuringPronunciationPreventsNativeSynthesis() = runTest {
        var stopped = false
        val session = RecordingSession(RussianPronunciation { stopped = true; it.text })
        val renderer = SpeechRenderer(session, { stopped }) { "Empty PCM" }
        try {
            renderer.render(segment, voice, 1)
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertTrue(session.spoken.isEmpty())
        }
    }

    @Test fun stressMarkersDoNotIntroduceAnExtraPauseAtTheLengthLimit() {
        val text = "д+ома ".repeat(48).trim()
        assertEquals(listOf(SpeechClause(text, 320)), teraClauses(text, 320))
    }

    @Test fun importedModelsDoNotReceiveTeraMarkupOrNeighboringText() = runTest {
        val session = RecordingSession(null)
        renderer(session).render(segment.copy(contextBefore = "дверной"), voice, 1)
        assertEquals(listOf("замок"), session.spoken)
    }

    @Test fun extraSpeedCompressesCachedSpeechAndPauseOnceWithoutMutatingTheOriginal() = runTest {
        val session = RecordingSession(accent())
        val renderer = renderer(session)
        val original = renderer.render(segment, voice.copy(speed = 1f), null)!!
        val saved = original.audio.samples.copyOf()
        val fast = renderer.render(segment, voice.copy(speed = 3f), null)!!
        assertEquals(1f, fast.playbackSpeed, 0f)
        assertEquals(16_000, fast.audio.sampleRate)
        assertEquals((saved.size + 2) / 3, fast.audio.samples.size)
        val legacy = renderer.render(segment, voice.copy(speed = 5f), null)!!
        assertEquals(1f, legacy.playbackSpeed, 0f)
        assertArrayEquals(fast.audio.samples, legacy.audio.samples, 0f)
        assertTrue(fast.audio.samples.any { it > 0.01f })
        assertTrue(fast.audio.samples.takeLast(800).all { it == 0f })
        assertArrayEquals(saved, original.audio.samples, 0f)
        assertEquals(1f, session.voices.single().speed, 0f)
        assertSame(segment, fast.segment)
    }

    private fun renderer(session: TtsSynthesisSession) = SpeechRenderer(session, { false }) { "Empty PCM" }

    private inner class RecordingSession(private val accentizer: RussianPronunciation?) : TtsSynthesisSession {
        val spoken = mutableListOf<String>()
        val voices = mutableListOf<VoiceProfile>()
        var clauses = emptyList<SpeechClause>()
        override val pronunciationRevision get() = accentizer?.revision ?: 0L

        override fun prepareClauses(
            segment: TextSegment,
            normalized: SpeechTextNormalizer.NormalizedSpeech,
            bookId: Long?,
            isCancelled: () -> Boolean,
        ): List<SpeechClause> {
            clauses = if (accentizer == null) super.prepareClauses(segment, normalized, bookId, isCancelled)
            else TeraTtsTextPrep.prepareClauses(segment, normalized, bookId, indexer, accentizer, isCancelled)
            return clauses
        }

        override fun synthesize(
            text: String,
            voice: VoiceProfile,
            language: String,
            isCancelled: () -> Boolean,
        ): SynthesizedAudio {
            spoken += text
            voices += voice
            return SynthesizedAudio(FloatArray(800) { 0.1f }, 16_000)
        }

        override fun release() = Unit
    }
}
