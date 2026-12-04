package com.TopMob.bookmt.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextNormalizerTest {

    @Test
    fun `detects Russian and English text`() {
        assertEquals("ru", SpeechTextNormalizer.detectLanguage("Привет, мир!"))
        assertEquals("en", SpeechTextNormalizer.detectLanguage("Hello, world!"))
        assertEquals("ru", SpeechTextNormalizer.detectLanguage("Слово Java в русском тексте"))
    }

    @Test
    fun `expands Russian numbers, percentages, Roman numerals and abbreviations`() {
        val normalized = SpeechTextNormalizer.normalize("Глава IV: в 1984 г. рост составил 25% и т.д.[1]")
        assertEquals("ru", normalized.language)
        assertTrue(normalized.text.contains("Глава четыре"))
        assertTrue(normalized.text.contains("одна тысяча девятьсот восемьдесят четыре года"))
        assertTrue(normalized.text.contains("двадцать пять процентов"))
        assertTrue(normalized.text.contains("и так далее"))
        assertTrue(!normalized.text.contains("[1]"))
    }

    @Test
    fun `cleans English footnotes and abbreviations`() {
        val normalized = SpeechTextNormalizer.normalize("Dr. Smith saw 50% growth[2].")
        assertEquals("en", normalized.language)
        assertEquals("Doctor Smith saw 50 percent growth.", normalized.text)
    }
}
