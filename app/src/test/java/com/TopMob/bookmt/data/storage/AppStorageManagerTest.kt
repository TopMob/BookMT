package com.TopMob.bookmt.data.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppStorageManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `measure reports all categories and clearReadingCache preserves owned files`() {
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")

        val bookFile = File(filesDir, "books/book1.fb2").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(1200))
        }
        val coverFile = File(filesDir, "covers/cover1.img").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(300))
        }
        val fontFile = File(filesDir, "fonts/custom.ttf").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(450))
        }
        val ttsFile = File(filesDir, "tts_teratts_models/vocoder.onnx").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(2000))
        }
        val importedTtsFile = File(filesDir, "tts_models/m1/model.onnx").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(500))
        }
        File(cacheDir, "reader-documents/doc1/0.block").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(800))
        }
        File(cacheDir, "temp.pdf").writeBytes(ByteArray(250))

        val before = AppStorageManager.measure(filesDir, cacheDir)
        assertEquals(1200L, before.booksBytes)
        assertEquals(750L, before.coversAndFontsBytes)
        assertEquals(2500L, before.ttsModelsBytes)
        assertEquals(800L, before.readingCacheBytes)

        val freed = AppStorageManager.clearReadingCache(cacheDir)
        assertEquals(800L, freed)

        val after = AppStorageManager.measure(filesDir, cacheDir)
        assertEquals(0L, after.readingCacheBytes)
        assertEquals(1200L, after.booksBytes)
        assertEquals(750L, after.coversAndFontsBytes)
        assertEquals(2500L, after.ttsModelsBytes)
        assertTrue(File(cacheDir, "temp.pdf").isFile)
        assertTrue(bookFile.isFile)
        assertTrue(coverFile.isFile)
        assertTrue(fontFile.isFile)
        assertTrue(ttsFile.isFile)
        assertTrue(importedTtsFile.isFile)
    }
}
