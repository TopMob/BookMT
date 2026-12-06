package com.TopMob.bookmt.data.importing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentImportFilterTest {
    @Test
    fun `isSupportedBookFile accepts book formats and rejects hidden or unrelated files`() {
        assertTrue(DocumentImport.isSupportedBookFile("novel.epub", null))
        assertTrue(DocumentImport.isSupportedBookFile("novel.fb2", null))
        assertTrue(DocumentImport.isSupportedBookFile("novel.fb2.zip", "application/zip"))
        assertTrue(DocumentImport.isSupportedBookFile("manual.pdf", null))
        assertTrue(DocumentImport.isSupportedBookFile("notes.txt", null))
        assertTrue(DocumentImport.isSupportedBookFile("readme.md", null))
        assertTrue(DocumentImport.isSupportedBookFile("book_no_ext", "application/fb2+zip"))
        assertTrue(DocumentImport.isSupportedBookFile("book_no_ext", "application/x-fictionbook+zip"))

        assertFalse(DocumentImport.isSupportedBookFile("", null))
        assertFalse(DocumentImport.isSupportedBookFile(".DS_Store", null))
        assertFalse(DocumentImport.isSupportedBookFile("._novel.fb2", null))
        assertFalse(DocumentImport.isSupportedBookFile("cover.jpg", "image/jpeg"))
        assertFalse(DocumentImport.isSupportedBookFile("archive.zip", "application/zip"))
    }
}
