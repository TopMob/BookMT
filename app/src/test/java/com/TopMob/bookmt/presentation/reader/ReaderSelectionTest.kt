package com.TopMob.bookmt.presentation.reader

import com.TopMob.bookmt.presentation.reader.components.expandSelectionToParagraph
import com.TopMob.bookmt.presentation.reader.components.expandSelectionToSentence
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderSelectionTest {

    @Test
    fun expandsSelectionToSentenceAndParagraph() {
        val text = "Первое предложение. Второе предложение тут!\nВторой абзац начинается здесь."
        val wordStart = text.indexOf("предложение тут")
        val wordEnd = wordStart + "предложение".length

        val sentence = expandSelectionToSentence(text, wordStart, wordEnd)
        assertEquals("Второе предложение тут!", text.substring(sentence.min, sentence.max))

        val paragraph = expandSelectionToParagraph(text, wordStart, wordEnd)
        assertEquals("Первое предложение. Второе предложение тут!", text.substring(paragraph.min, paragraph.max))
    }
}
