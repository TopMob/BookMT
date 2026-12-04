package com.TopMob.bookmt.data.parser

import com.TopMob.bookmt.domain.model.BookFormat
import com.TopMob.bookmt.domain.parser.BookParseException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Fb2ZipTest {

    @Test
    fun detectsFb2ZipFormatAndStripsExtension() {
        assertEquals(BookFormat.FB2, BookFormat.fromFileName("WarAndPeace.fb2.zip"))
        assertEquals(BookFormat.FB2, BookFormat.fromFileName("BOOK.FB2.ZIP"))
        assertEquals("WarAndPeace", stripFb2Extension("WarAndPeace.fb2.zip"))
        assertEquals("BOOK", stripFb2Extension("BOOK.FB2.ZIP"))
        assertEquals("plain", stripFb2Extension("plain.fb2"))
    }

    @Test
    fun passesThroughPlainFb2Stream() {
        val xml = "<?xml version=\"1.0\"?><FictionBook/>"
        val content = openFb2Stream(ByteArrayInputStream(xml.toByteArray())).bufferedReader().use { it.readText() }
        assertEquals(xml, content)
    }

    @Test
    fun unwrapsFb2InsideZipSkippingMacOsMetadata() {
        val xml = "<?xml version=\"1.0\"?><FictionBook><body><section><p>Привет</p></section></body></FictionBook>"
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("__MACOSX/._book.fb2"))
            zos.write("junk".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("folder/book.fb2"))
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val unwrapped = openFb2Stream(ByteArrayInputStream(baos.toByteArray())).bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertEquals(xml, unwrapped)
    }

    @Test
    fun rejectsZipWithoutFb2Entry() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("readme.txt"))
            zos.write("not a book".toByteArray())
            zos.closeEntry()
        }
        var threw = false
        try {
            openFb2Stream(ByteArrayInputStream(baos.toByteArray()))
        } catch (_: BookParseException) {
            threw = true
        }
        assertTrue(threw)
    }
}
