package com.TopMob.bookmt

import androidx.test.platform.app.InstrumentationRegistry
import com.TopMob.bookmt.data.pdf.PdfDocumentHelper
import com.TopMob.bookmt.data.pdf.PdfDocumentSession
import com.tom_roush.pdfbox.cos.COSName
import com.TopMob.bookmt.data.pdf.PdfOpenResult
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PdfDocumentSessionTest {
    @Test(timeout = 15_000)
    fun circularOutlineStopsAtRepeatedItem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PdfDocumentHelper.ensureInitialized(context)
        val doc = PDDocument()
        PdfDocumentSession(doc).use { session ->
            val page = PDPage()
            doc.addPage(page)
            val root = PDDocumentOutline()
            val item = PDOutlineItem().apply {
                title = "First"
                destination = PDPageFitDestination().also { it.page = page }
            }
            root.addLast(item)
            doc.documentCatalog.documentOutline = root
            item.cosObject.setItem(COSName.NEXT, item.cosObject)
            assertEquals(listOf("First"), session.extractOutline().map { it.title })
        }
    }

    @Test
    fun opensAes256WithPasswordWithoutCertificateLibraries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PdfDocumentHelper.ensureInitialized(context)
        org.junit.Assert.assertThrows(ClassNotFoundException::class.java) {
            Class.forName("org.bouncycastle.est.jcajce.JcaJceUtils", false, context.classLoader)
        }
        val file = File.createTempFile("session-aes-", ".pdf", context.cacheDir)
        try {
            PDDocument().use { doc ->
                doc.addPage(PDPage())
                doc.protect(StandardProtectionPolicy("owner", "pass", AccessPermission()).apply {
                    encryptionKeyLength = 256
                    isPreferAES = true
                })
                doc.save(file)
            }
            assertTrue(PdfDocumentHelper.openDocument(context, file) is PdfOpenResult.PasswordRequired)
            val opened = PdfDocumentHelper.openDocument(context, file, "pass") as PdfOpenResult.Opened
            opened.session.use { assertEquals(1, it.pageCount) }
        } finally {
            file.delete()
        }
    }


    @Test
    fun openExtractSearchOutlineAndDecryptPdf() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PdfDocumentHelper.ensureInitialized(context)

        val plainFile = File.createTempFile("session-plain-", ".pdf", context.cacheDir)
        val encryptedFile = File.createTempFile("session-enc-", ".pdf", context.cacheDir)
        val decryptedFile = File.createTempFile("session-dec-", ".pdf", context.cacheDir)

        try {
            PDDocument().use { doc ->
                doc.documentInformation.apply {
                    title = "Sample Offline PDF"
                    author = "BookMT Author"
                    subject = "Verification"
                }

                val page1 = PDPage()
                val page2 = PDPage()
                doc.addPage(page1)
                doc.addPage(page2)

                PDPageContentStream(doc, page1).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 12f)
                    stream.newLineAtOffset(50f, 700f)
                    stream.showText("First page alpha content")
                    stream.endText()
                }
                PDPageContentStream(doc, page2).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 12f)
                    stream.newLineAtOffset(50f, 700f)
                    stream.showText("Second chapter needle phrase")
                    stream.endText()
                }

                val outline = PDDocumentOutline()
                val item2 = PDOutlineItem().apply {
                    title = "Chapter Two"
                    destination = PDPageFitDestination().apply { page = page2 }
                }
                outline.addLast(item2)
                doc.documentCatalog.documentOutline = outline

                doc.save(plainFile)

                val policy = StandardProtectionPolicy("owner123", "secret", AccessPermission())
                policy.encryptionKeyLength = 128
                doc.protect(policy)
                doc.save(encryptedFile)
            }

            val meta = PdfDocumentHelper.extractMetadata(context, plainFile, "fallback")
            assertEquals("Sample Offline PDF", meta.title)
            assertEquals("BookMT Author", meta.author)
            assertEquals("Verification", meta.description)

            val needsPassword = PdfDocumentHelper.openDocument(context, encryptedFile)
            assertTrue(needsPassword is PdfOpenResult.PasswordRequired)
            assertFalse((needsPassword as PdfOpenResult.PasswordRequired).wrongPassword)

            val wrong = PdfDocumentHelper.openDocument(context, encryptedFile, "badpass")
            assertTrue(wrong is PdfOpenResult.PasswordRequired)
            assertTrue((wrong as PdfOpenResult.PasswordRequired).wrongPassword)

            val unlocked = PdfDocumentHelper.openDocument(context, encryptedFile, "secret")
            assertTrue(unlocked is PdfOpenResult.Opened)
            (unlocked as PdfOpenResult.Opened).session.use { session ->
                assertEquals(2, session.pageCount)

                val toc = session.extractOutline()
                assertEquals(1, toc.size)
                assertEquals("Chapter Two", toc[0].title)
                assertEquals(1, toc[0].pageIndex)

                val pageText = session.extractPageText(1)
                assertTrue(pageText.contains("needle"))

                val hits = PdfDocumentHelper.searchPages(session.pageCount, "needle") {
                    session.extractPageText(it)
                }
                assertEquals(1, hits.size)
                assertEquals(1, hits[0].pageIndex)

                session.saveDecryptedCopy(decryptedFile)
            }

            val reopened = PdfDocumentHelper.openDocument(context, decryptedFile)
            assertTrue(reopened is PdfOpenResult.Opened)
            (reopened as PdfOpenResult.Opened).session.close()
        } finally {
            plainFile.delete()
            encryptedFile.delete()
            decryptedFile.delete()
        }
    }
}
