package com.TopMob.bookmt.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class TeraTtsPrepTest {

    @Test fun expressivePunctuationSurvivesFilteringAndLongClausesPreferMeaningfulBreaks() {
        val indexer = TeraUnicodeIndexer(IntArray(65_536) { it })
        fun input(text: String) = TeraTtsTextPrep.prepare(text, "ru", indexer)!!.modelIds
            .map { it.toInt().toChar() }.joinToString("")
        assertEquals("<ru>Правда?</ru>", input("Правда?.."))
        assertEquals("<ru>Правда?!</ru>", input("Правда?!"))
        assertEquals("<ru>Да!</ru>", input("Да!!!"))
        assertEquals("<ru>Я... я подожду.</ru>", input("Я…я подожду."))
        val first = "д+олго ".repeat(24) + "жд+али,"
        val second = "а потом " + "пошл+и ".repeat(20).trim()
        assertEquals(listOf(SpeechClause(first, 150), SpeechClause(second, 550)), teraClauses("$first $second", 550))
    }

    @Test fun overlongUnknownWordsBypassTheClassifierWithoutDroppingTheSentence() {
        val seen = mutableListOf<Int>()
        val accent = RuAccent(
            BinaryAccentTable(ByteBuffer.wrap("BMTA\u0000\u0000\u0000\u0000".toByteArray())),
            BinaryStringMap(ByteBuffer.wrap("BMTM\u0000\u0000\u0000\u0000".toByteArray())),
            object : CharAccentPredictor {
                override fun putAccent(word: String): String {
                    seen += word.length
                    return word
                }
                override fun close() = Unit
            },
        )
        val input = listOf(58, 59, 80, 120, 240, 6).joinToString(" ") { "зю".repeat(120).take(it) }
        assertEquals(input, accent.processAll(input))
        assertEquals(listOf(58, 6), seen)
    }

    @Test fun importedVoiceLabelsUseWholeWords() {
        val female = com.TopMob.bookmt.domain.model.SpeakerRole.FEMALE_CHARACTER
        val male = com.TopMob.bookmt.domain.model.SpeakerRole.MALE_CHARACTER
        for (name in listOf("female", "woman", "ru_f1", "af_heart")) assertEquals(female, voiceRoleHint(name))
        for (name in listOf("male", "man", "ru_m2", "bm_george")) assertEquals(male, voiceRoleHint(name))
        assertEquals(null, voiceRoleHint("german"))
    }

    @Test fun expandedNumbersAreBoundedForSynthesis() {
        val text = SpeechTextNormalizer.normalize("123456789 ".repeat(20)).text
        val chunks = teraClauses(text, 550)
        assertTrue(chunks.size > 1 && chunks.all { it.text.length <= 240 })
        assertEquals(text, chunks.joinToString(" ") { it.text })
        assertEquals(550, chunks.last().pauseAfterMs)
    }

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

        fun ids(text: String) = TeraTtsTextPrep.prepare(text, "ru", indexer, ruAccent)!!.modelIds
        org.junit.Assert.assertArrayEquals(ids("Дверной замо́к"), ids("Дверной зам+ок"))
        org.junit.Assert.assertArrayEquals(ids("Однажды в+ечером он увидел елку"), ids("Однажды вечером он увидел елку"))
        assertTrue(!ids("за́мок").contentEquals(ids("замо́к")))
        assertTrue(ruAccent.processAll("+атлас и елка").startsWith("+атлас"))
        assertTrue(ruAccent.processAll("Дверной замок").endsWith("зам+ок"))
        assertTrue(ruAccent.processAll("Старинный замок").endsWith("з+амок"))
        assertTrue(ruAccent.processAll("Она все еще ждала").contains("вс+ё"))
        assertTrue(ruAccent.processAll("Все уже здесь").startsWith("Вс+е"))
        assertTrue(ruAccent.processAll("Я плачу за билет").contains("плач+у"))
        assertTrue(ruAccent.processAll("Я плачу от боли").contains("пл+ачу"))
        assertTrue(ruAccent.processAll("Я плачу за закрытой дверью").contains("пл+ачу"))
        val en = TeraTtsTextPrep.prepare("Hello, world!", "en", indexer, ruAccent)
        assertNotNull(en)
        assertEquals(en!!.modelIds.size, en.durationIds.size)
    }
}
