package com.TopMob.bookmt.audit

import com.TopMob.bookmt.core.common.DefaultDispatcherProvider
import com.TopMob.bookmt.data.tts.HeuristicTextAnalyzer
import com.TopMob.bookmt.data.tts.SpeechTextNormalizer
import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.tts.*
import com.TopMob.bookmt.domain.usecase.ReadAloudUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AuditExamplesTest {
    private class Sink : TtsEngine {
        val received = mutableListOf<TextSegment>()
        override val state = MutableStateFlow(TtsPlaybackState())
        override suspend fun prepare(assignment: VoiceAssignment, bookId: Long?) = Unit
        override suspend fun availableVoices() = emptyList<VoiceProfile>()
        override suspend fun speak(segments: List<TextSegment>) { received.addAll(segments) }
        override fun pause() = Unit
        override fun resume() = Unit
        override fun stop() = Unit
        override fun release() = Unit
    }

    private fun book(vararg parts: String, shared: Boolean = true): BookContent {
        var offset = 0
        val chapters = parts.mapIndexed { i, t ->
            Chapter(i, "", t, offset, if (shared) "one" else "new$i", if (shared) offset else 0)
                .also { offset += t.length }
        }
        return BookContent("Book", null, chapters, TableOfContents.EMPTY)
    }

    private fun segments(content: BookContent, multi: Boolean = false): List<TextSegment> {
        val engine = Sink()
        runBlocking {
            ReadAloudUseCase(engine, HeuristicTextAnalyzer(DefaultDispatcherProvider()))
                .start(content, 0, sentencePauseMs = 220, paragraphPauseMs = 550, multiVoice = multi)
        }
        return engine.received
    }

    @Test fun noParagraphPauseInsideOneSource() {
        val result = segments(book("Он поднял ", "глаза и улыбнулся."))
        assertFalse(result.dropLast(1).any { it.pauseAfterMs >= 550 })
    }

    @Test fun noCutInsideWordAtAnalyzerLimit() {
        val text = "слово ".repeat(682) + "продолжение текста."
        assertTrue(segments(book(text), multi = true).any { "продолжение" in it.text })
    }

    @Test fun preserveSentenceAfterAbbreviation() {
        val result = segments(book("Цена 1 руб. На столе 2 книги."))
        assertEquals(2, result.size)
        assertEquals("Цена один рубль.", SpeechTextNormalizer.normalize(result.first().text).text)
    }

    @Test fun decimalPercentIsOneExpression() {
        val text = SpeechTextNormalizer.normalize("Темп вырос на 12,5%.").text
        assertEquals("Темп вырос на двенадцать целых пять десятых процента.", text)
    }

    @Test fun preferFullContextToNearbyDuplicate() {
        val quote = "Это достаточно длинная повторяющаяся цитата в начале повествования. ".repeat(2)
        val intro = "Уникальная фраза перед подлинной цитатой автора. "
        val old = book(intro + quote)
        val anchor = TextAnchors.capture(old, intro.length)!!.encode()
        val updated = book("Не тот абзац. " + quote, "а".repeat(300), "б".repeat(300),
            "в".repeat(300), "г".repeat(300), intro + quote, shared = false)
        val result = TextAnchors.resolve(updated, anchor, intro.length)
        assertEquals(updated.chapters.last().startOffset + intro.length, result.offset)
        assertTrue(result.matched)
    }

    @Test fun skipUsesSameBoundariesAsMultiVoice() = runBlocking {
        val content = book("— Подожди, — сказал он, — я вернусь.")
        val actual = segments(content, multi = true)
        assertTrue(actual.size > 1)
        val reader = ReadAloudUseCase(Sink(), HeuristicTextAnalyzer(DefaultDispatcherProvider()))
        val next = reader.adjacentPhraseOffset(content, actual.first().startOffset, 1, multiVoice = true)
        assertEquals(actual.first().startOffset, reader.adjacentPhraseOffset(content, actual[1].startOffset, -1, true))
        assertEquals(actual[1].startOffset, next)
    }

    @Test fun clearReadingCachePreservesOtherWork() {
        val cache = java.nio.file.Files.createTempDirectory("bookmt-audit").toFile()
        val snapshot = cache.resolve("library-backup-example.db")
        try {
            snapshot.writeText("fake")
            com.TopMob.bookmt.data.storage.AppStorageManager.clearReadingCache(cache)
            assertTrue(snapshot.isFile)
        } finally {
            snapshot.delete()
            cache.delete()
        }
    }

    @Test fun zipHeaderCanArriveInSeveralReads() {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use {
            it.putNextEntry(java.util.zip.ZipEntry("book.fb2"))
            it.write("<FictionBook/>".toByteArray())
            it.closeEntry()
        }
        val stream = object : java.io.ByteArrayInputStream(bytes.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(2, len))
        }
        val decoded = com.TopMob.bookmt.data.parser.openFb2Stream(stream).use { it.readBytes() }
        assertArrayEquals("<FictionBook/>".toByteArray(), decoded)
    }
}
