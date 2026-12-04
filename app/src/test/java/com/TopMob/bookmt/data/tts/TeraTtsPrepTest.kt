package com.TopMob.bookmt.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class TeraTtsPrepTest {

    private fun assetRoot(): File {
        val candidates = listOf(
            File(".tts-cache/assets/tts/teratts"),
            File("../.tts-cache/assets/tts/teratts"),
        )
        return candidates.firstOrNull { it.isDirectory } ?: candidates.first()
    }

    @Test
    fun ruAccentBinaryTablesResolveRussianWordsAndPreserveCase() {
        val root = assetRoot()
        val accentsFile = File(root, "ruaccent/dictionary/accents.bin")
        val yoFile = File(root, "ruaccent/dictionary/yo_words.bin")
        assumeTrue("TeraTTS assets not staged", accentsFile.isFile && yoFile.isFile)

        val ruAccent = RuAccent(
            accents = BinaryAccentTable(ByteBuffer.wrap(accentsFile.readBytes())),
            yoWords = BinaryStringMap(ByteBuffer.wrap(yoFile.readBytes())),
        )

        val accented = ruAccent.processAll("Живьём брать! Стало темно, и вперёд рванули огромные волколаки.")
        assertTrue("Expected +ё in Живьём, got: $accented", accented.contains("Живь+ём"))
        assertTrue("Expected +ё in вперёд, got: $accented", accented.contains("впер+ёд"))
        assertTrue("Expected stress on темно, got: $accented", accented.contains("темн+о"))
        assertTrue("Expected stress on огромные, got: $accented", accented.contains("огр+омные"))

        val yoConverted = ruAccent.processAll("Подъемник работает.")
        assertTrue("Expected ё restoration, got: $yoConverted", yoConverted.contains("Подъ+ёмник"))
    }

    @Test
    fun textPrepEncodesRussianAndEnglishWithLanguageTags() {
        val root = assetRoot()
        val indexerFile = File(root, "unicode_indexer.bin")
        val accentsFile = File(root, "ruaccent/dictionary/accents.bin")
        val yoFile = File(root, "ruaccent/dictionary/yo_words.bin")
        assumeTrue("TeraTTS assets not staged", indexerFile.isFile && accentsFile.isFile)

        val indexer = TeraUnicodeIndexer.fromStream(indexerFile.inputStream())
        val ruAccent = RuAccent(
            accents = BinaryAccentTable(ByteBuffer.wrap(accentsFile.readBytes())),
            yoWords = BinaryStringMap(ByteBuffer.wrap(yoFile.readBytes())),
        )

        val ru = TeraTtsTextPrep.prepare("То и дело долетали команды, холм озарялся огнём.", "ru", indexer, ruAccent)
        assertNotNull(ru)
        assertTrue("modelIds should include + stress markers", ru!!.modelIds.size > ru.durationIds.size)

        val en = TeraTtsTextPrep.prepare("Hello, world!", "en", indexer, ruAccent)
        assertNotNull(en)
        assertEquals(en!!.modelIds.size, en.durationIds.size)
    }
}
