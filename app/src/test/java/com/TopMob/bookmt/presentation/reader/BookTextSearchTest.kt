package com.TopMob.bookmt.presentation.reader

import com.TopMob.bookmt.domain.model.BookContent
import com.TopMob.bookmt.domain.model.Chapter
import com.TopMob.bookmt.domain.model.TableOfContents
import com.TopMob.bookmt.domain.tts.TtsStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookTextSearchTest {

    private fun contentOf(vararg texts: String): BookContent {
        var offset = 0
        val chapters = texts.mapIndexed { index, text ->
            Chapter(index = index, title = "Chapter ${index + 1}", text = text, startOffset = offset).also {
                offset += text.length
            }
        }
        return BookContent(
            title = "Test Book",
            author = "Author",
            chapters = chapters,
            tableOfContents = TableOfContents(emptyList()),
        )
    }

    @Test
    fun `finds case-insensitive matches inside and across chapter boundaries`() = runTest {
        val content = contentOf("Hello wor", "ld and hello WORLD!")

        val results = BookTextSearch.find(content, "world", limit = 10)

        assertEquals(2, results.size)
        assertEquals(6, results[0].offset)
        assertEquals("Chapter 1", results[0].chapter)
        assertTrue(results[0].excerpt.contains("Hello world"))
        assertEquals(22, results[1].offset)
        assertEquals("Chapter 2", results[1].chapter)
    }

    @Test
    fun `finds single character queries and respects limit`() = runTest {
        val content = contentOf("ababa", "bab")

        val results = BookTextSearch.find(content, "a", limit = 3)

        assertEquals(3, results.size)
        assertEquals(listOf(0, 2, 4), results.map { it.offset })
    }

    @Test
    fun `tts status flags match active and running states`() {
        assertTrue(TtsStatus.PREPARING.isActive)
        assertTrue(TtsStatus.PLAYING.isActive)
        assertTrue(TtsStatus.PAUSED.isActive)
        assertFalse(TtsStatus.IDLE.isActive)
        assertFalse(TtsStatus.STOPPED.isActive)
        assertFalse(TtsStatus.ERROR.isActive)

        assertTrue(TtsStatus.PREPARING.isRunning)
        assertTrue(TtsStatus.PLAYING.isRunning)
        assertFalse(TtsStatus.PAUSED.isRunning)
        assertFalse(TtsStatus.IDLE.isRunning)
    }
}
