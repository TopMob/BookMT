package com.TopMob.bookmt.data.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDocumentHelperTest {

    @Test
    fun buildBookMetadata_usesTrimmedFieldsAndCover() {
        val cover = byteArrayOf(1, 2, 3)
        val meta = PdfDocumentHelper.buildBookMetadata(
            rawTitle = "  Dune  ",
            rawAuthor = " Frank Herbert ",
            rawSubject = " Sci-Fi ",
            fallbackTitle = "dune",
            coverImageBytes = cover,
        )

        assertEquals("Dune", meta.title)
        assertEquals("Frank Herbert", meta.author)
        assertEquals("Sci-Fi", meta.description)
        assertArrayEquals(cover, meta.coverImageBytes)
    }

    @Test
    fun buildBookMetadata_ignoresBlankFieldsAndFallsBack() {
        val fromFile = PdfDocumentHelper.buildBookMetadata(
            rawTitle = "   ",
            rawAuthor = "",
            rawSubject = " \n ",
            fallbackTitle = "my-book",
        )
        assertEquals("my-book", fromFile.title)
        assertNull(fromFile.author)
        assertNull(fromFile.description)

        val defaultTitle = PdfDocumentHelper.buildBookMetadata(
            rawTitle = null,
            rawAuthor = null,
            rawSubject = null,
            fallbackTitle = "",
        )
        assertEquals("PDF", defaultTitle.title)
    }

    @Test
    fun extractSnippet_shortTextAndEllipsisAndWhitespaceNormalization() {
        val short = PdfDocumentHelper.extractSnippet("Hello\nworld\tfrom PDF", matchStart = 6, queryLength = 5, radius = 60)
        assertEquals("Hello world from PDF", short)

        val longText = "a".repeat(80) + "  target\nword  " + "b".repeat(80)
        val start = longText.indexOf("target")
        val sliced = PdfDocumentHelper.extractSnippet(longText, matchStart = start, queryLength = 6, radius = 20)
        assertTrue(sliced.startsWith("…"))
        assertTrue(sliced.endsWith("…"))
        assertTrue(sliced.contains("target word"))
        assertTrue(!sliced.contains("\n"))
    }

    @Test
    fun searchPages_caseInsensitiveMultiMatchAndCap() = runTest {
        val pages = listOf(
            "Alpha beta Alpha",
            "No hit on this page",
            "alpha gamma",
        )
        val allMatches = PdfDocumentHelper.searchPages(pages.size, "ALPHA", maxResults = 10) { pages[it] }
        assertEquals(3, allMatches.size)
        assertEquals(0, allMatches[0].pageIndex)
        assertEquals(0, allMatches[0].matchIndexInPage)
        assertEquals(0, allMatches[1].pageIndex)
        assertEquals(1, allMatches[1].matchIndexInPage)
        assertEquals(2, allMatches[2].pageIndex)

        val blank = PdfDocumentHelper.searchPages(pages.size, "   ", maxResults = 10) { pages[it] }
        assertTrue(blank.isEmpty())

        val capped = PdfDocumentHelper.searchPages(pages.size, "alpha", maxResults = 2) { pages[it] }
        assertEquals(2, capped.size)
    }

    @Test
    fun searchPages_respectsCancellation() = runTest {
        var cancelled = false
        val job = launch {
            try {
                PdfDocumentHelper.searchPages(100, "needle") { page ->
                    if (page == 3) cancel()
                    "needle"
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        job.join()
        assertTrue(cancelled)
    }
}
