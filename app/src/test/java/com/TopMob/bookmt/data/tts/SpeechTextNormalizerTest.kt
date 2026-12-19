package com.TopMob.bookmt.data.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextNormalizerTest {

    @Test fun typographicHyphensKeepParticlesAndWordPartsSeparate() {
        assertEquals("Когда-то давным-давно кто-то сказал мне это.",
            SpeechTextNormalizer.normalize("Когда\u2011то давным\u2010давно кто-то ска\u00ADзал мне это.").text)
    }

    @Test fun pairedRussianInitialsAreSpokenWithoutSentenceBreaks() {
        assertEquals("А эс Пушкин и эн вэ Гоголь.", SpeechTextNormalizer.normalize("А.С. Пушкин и Н. В. Гоголь.").text)
        assertEquals("В г. Москве.", SpeechTextNormalizer.normalize("В г. Москве.").text)
    }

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
        assertTrue(normalized.text.contains("тысяча девятьсот восемьдесят четвёртом году"))
        assertTrue(normalized.text.contains("двадцать пять процентов"))
        assertTrue(normalized.text.contains("и так далее"))
        assertTrue(!normalized.text.contains("[1]"))
    }

    @Test
    fun expressionsRemainWhole() {
        assertEquals("Цена одна тысяча пятьсот рублей.", SpeechTextNormalizer.normalize("Цена 1\u00a0500 ₽.").text)
        assertEquals("На столе две книги.", SpeechTextNormalizer.normalize("На столе 2 книги.").text)
        assertEquals("В комнате плюс двадцать градусов.", SpeechTextNormalizer.normalize("В комнате +20 градусов.").text)
        assertEquals("Время десять ноль пять, дата двенадцатое марта две тысячи двадцать четвёртого года.",
            SpeechTextNormalizer.normalize("Время 10:05, дата 12.03.2024.").text)
        assertEquals("В две тысячи третьем году.", SpeechTextNormalizer.normalize("В 2003 г.").text)
        assertEquals("один рубль.", SpeechTextNormalizer.normalize("1 руб.").text)
    }

    @Test
    fun `cleans English footnotes and abbreviations`() {
        val normalized = SpeechTextNormalizer.normalize("Dr. Smith saw 50% growth[2].")
        assertEquals("en", normalized.language)
        assertEquals("Doctor Smith saw 50 percent growth.", normalized.text)
    }
}
