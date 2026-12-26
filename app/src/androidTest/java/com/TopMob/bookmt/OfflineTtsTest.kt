package com.TopMob.bookmt

import android.content.Context
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.TopMob.bookmt.data.tts.DefaultVoices
import com.TopMob.bookmt.data.tts.OnnxTtsEngine
import com.TopMob.bookmt.data.tts.SpeechTextNormalizer
import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.Chapter
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.TableOfContents
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.tts.TtsEngine
import com.TopMob.bookmt.domain.tts.TtsStatus
import com.TopMob.bookmt.domain.usecase.ReadAloudUseCase
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Real JNI + packaged models: no mock synthesis, network, or Android system voice. */
class OfflineTtsTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun offlineRuntimeHasNoNetworkPermissionsOrTelemetryProvider() {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS or android.content.pm.PackageManager.GET_PROVIDERS)
        assertFalse(info.requestedPermissions.orEmpty().any {
            it == android.Manifest.permission.INTERNET || it == android.Manifest.permission.ACCESS_NETWORK_STATE
        })
        assertFalse(info.providers.orEmpty().any { it.name == "ai.onnxruntime.TelemetryInitializer" })
        for (name in listOf("ai.onnxruntime.TelemetryInitializer", "ai.onnxruntime.telemetry.HttpClient")) {
            assertThrows(ClassNotFoundException::class.java) { Class.forName(name, false, context.classLoader) }
        }
    }

    @Test fun bundledStressUsesContextAndRespectsAuthorMarks() {
        val session = OnnxTtsEngine.createBundledSession(context)
        try {
            fun pronounce(text: String, before: String = ""): String {
                val segment = TextSegment(text, SpeakerRole.NARRATOR, 0, contextBefore = before)
                return session.prepareClauses(segment, SpeechTextNormalizer.normalize(text), null).single().text
            }
            assertEquals("зам+ок.", pronounce("замок.", "Мы повесили на дверь новый"))
            assertEquals("з+амок.", pronounce("з+амок.", "Мы повесили на дверь новый"))
            assertTrue(pronounce("Пекарь просеял муку через сито.").contains("мук+у"))
            assertTrue(pronounce("Он не мог больше выносить эту муку.").contains("м+уку"))
            val locks = pronounce("Старинный замок и навесной замок.")
            assertTrue(locks.indexOf("з+амок") >= 0 && locks.indexOf("зам+ок") > locks.indexOf("з+амок"))
            assertTrue(pronounce("Все ещё спали.").startsWith("Вс+е "))
            assertTrue(pronounce("Я плачу за закрытой дверью.").contains("пл+ачу"))
        } finally { session.release() }
    }

    @Test fun allBundledRussianVoicesProduceAudio() {
        val session = OnnxTtsEngine.createBundledSession(context)
        try {
            for (voice in DefaultVoices.allBundled) {
                val start = System.nanoTime()
                val audio = session.synthesize(
                    text = "Добрый вечер. За окном тихо шелестели деревья, и начиналась новая история.",
                    voice = voice,
                    language = "ru",
                    isCancelled = { false },
                )
                assertEquals(44_100, audio.sampleRate)
                assertTrue(audio.samples.size > audio.sampleRate)
                assertTrue(audio.samples.all { it.isFinite() })
                assertTrue(audio.samples.any { kotlin.math.abs(it) > 0.01f })
                Log.i("OfflineTtsTest", "${voice.id}: ${audio.samples.size / audio.sampleRate.toFloat()}s audio in ${(System.nanoTime() - start) / 1e9}s")
            }
        } finally { session.release() }
    }

    private suspend fun awaitPlayback(engine: TtsEngine) {
        val sessionId = engine.state.value.sessionId
        val result = withTimeout(120_000) {
            engine.state.first { it.sessionId != sessionId || it.status != TtsStatus.PREPARING }
        }
        assertEquals(sessionId, result.sessionId)
        assertEquals("Playback failed with " + result.errorMessage, TtsStatus.PLAYING, result.status)
    }

    @Test fun shortPhrasesAtTripleSpeedReachTheLastOffsetAndDrain() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val engine = EntryPointAccessors.fromApplication(context, DebugTtsEntryPoint::class.java).ttsEngine()
            runBlocking {
                try {
                    engine.prepare(DefaultVoices.assignment.copy(narrator = DefaultVoices.narrator.copy(speed = 3f)))
                    withTimeout(60_000) {
                        engine.speak(listOf(TextSegment("Да.", SpeakerRole.NARRATOR, 10),
                            TextSegment("Нет.", SpeakerRole.NARRATOR, 14)))
                    }
                    assertEquals(TtsStatus.IDLE, engine.state.value.status)
                    assertEquals(14, engine.state.value.currentOffset)
                } finally { engine.release() }
            }
        }
    }

    @Test fun pausedNarrationContinuesAcrossChaptersInBackground() {
        val first = "На пристани зажглись огни.\nРека затихла.\n"
        val second = "Взошла луна.\nВдали показался берег."
        val book = BookContent("Test", null, listOf(
            Chapter(0, "One", first, 0),
            Chapter(1, "Two", second, first.length),
        ), TableOfContents.EMPTY)
        val expected = listOf(0, first.indexOf("Река"), first.length, first.length + second.indexOf("Вдали"))
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            val engine = EntryPointAccessors.fromApplication(context, DebugTtsEntryPoint::class.java).ttsEngine()
            val reader = ReadAloudUseCase(engine)
            runBlocking {
                try {
                    reader.prepare(DefaultVoices.assignment)
                    val session = engine.state.value.sessionId
                    val offsets = mutableListOf<Int>()
                    val observer = launch(start = CoroutineStart.UNDISPATCHED) {
                        engine.state.collect { state ->
                            assertEquals(session, state.sessionId)
                            if (state.status == TtsStatus.PLAYING && offsets.lastOrNull() != state.currentOffset) {
                                offsets += state.currentOffset
                            }
                        }
                    }
                    val playback = launch(Dispatchers.Default) { reader.start(book, 0, 220, 550) }
                    awaitPlayback(engine)
                    engine.pause()
                    val paused = engine.state.value
                    assertEquals(TtsStatus.PAUSED, paused.status)
                    assertEquals(0, paused.currentOffset)
                    activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                    delay(3000)
                    assertEquals(paused, engine.state.value)
                    engine.resume()
                    withTimeout(90_000) {
                        engine.state.first { it.currentOffset >= first.length || !it.status.isActive }
                        activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                        playback.join()
                    }
                    observer.cancelAndJoin()
                    assertEquals(expected, offsets)
                    assertEquals(TtsStatus.IDLE, engine.state.value.status)
                    assertEquals(expected.last(), engine.state.value.currentOffset)
                } finally { engine.release() }
            }
        }
    }

    @Test fun foregroundPlaybackPausesResumesAndStops() {
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            val engine = EntryPointAccessors.fromApplication(context, DebugTtsEntryPoint::class.java).ttsEngine()
            runBlocking {
                try {
                    engine.prepare(DefaultVoices.assignment)
                    val playback = launch(Dispatchers.Default) {
                        // Backgrounding a cold activity may take longer than a single phrase.
                        // Keep audio queued until the test explicitly pauses and stops it.
                        val phrase = TextSegment("За окном тихо шелестели деревья, и начиналась новая история.",
                            SpeakerRole.NARRATOR, 137)
                        engine.speak(List(30) { phrase })
                    }
                    awaitPlayback(engine)
                    assertEquals(137, engine.state.value.currentOffset)
                    activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                    delay(250)
                    assertEquals(TtsStatus.PLAYING, engine.state.value.status)
                    engine.pause()
                    assertEquals(TtsStatus.PAUSED, engine.state.value.status)
                    delay(250)
                    assertEquals(TtsStatus.PAUSED, engine.state.value.status)
                    engine.resume()
                    assertEquals(TtsStatus.PLAYING, engine.state.value.status)
                    engine.stop()
                    withTimeout(10_000) { playback.join() }
                    assertEquals(TtsStatus.STOPPED, engine.state.value.status)
                    activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    repeat(3) { attempt ->
                        val bookId = 25L + attempt
                        engine.prepare(DefaultVoices.assignment, bookId = bookId)
                        val restarted = launch(Dispatchers.Default) {
                            engine.speak(listOf(TextSegment("Продолжается другая история.", SpeakerRole.NARRATOR, 42)))
                        }
                        awaitPlayback(engine)
                        assertEquals(bookId, engine.state.value.bookId)
                        assertEquals(42, engine.state.value.currentOffset)
                        engine.stop()
                        withTimeout(10_000) { restarted.join() }
                    }
                } finally { engine.release() }
            }
        }
    }
}
