package com.TopMob.bookmt.data.tts

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

class SileroStressTest {
    private fun accent(model: SileroPredictor, rules: PronunciationOverrides? = null) = RuAccent(
        BinaryAccentTable(ByteBuffer.wrap("BMTA\u0000\u0000\u0000\u0000".toByteArray())),
        BinaryStringMap(ByteBuffer.wrap("BMTM\u0000\u0000\u0000\u0000".toByteArray())),
        overrides = rules,
        silero = model,
    )

    @Test fun onlyUnmarkedRussianTargetsReachTheModelWithTheirOwnOffsets() {
        val rules = object : PronunciationOverrides {
            override val revision = 1L
            override fun lookup(bookId: Long?, word: String) = if (word == "атлас") "+атлас" else null
        }
        val model = SileroPredictor { text, targets, _ ->
            assertEquals("Вот замок, замок, з+амок, атлас, Latin здесь", text)
            assertEquals(mapOf(4 to "замок", 11 to "замок"), targets)
            mapOf(4 to "з+амок", 11 to "зам+ок")
        }
        val input = PronunciationInput("замок, замок, з+амок, атлас, Latin", "Вот", "здесь")
        assertEquals("з+амок, зам+ок, з+амок, +атлас, Latin", accent(model, rules).annotate(input))
    }

    @Test fun failedPredictorIsClosedOnceAndRuAccentContinues() {
        var calls = 0
        var closes = 0
        val model = object : SileroPredictor {
            override fun predict(window: String, targets: Map<Int, String>, isCancelled: () -> Boolean): Map<Int, String> {
                calls++
                throw IOException()
            }
            override fun close() { closes++ }
        }
        accent(model).use {
            repeat(2) { _ -> assertEquals("дверной зам+ок", it.processAll("дверной замок")) }
        }
        assertEquals(1, calls)
        assertEquals(1, closes)
    }

    @Test fun cancellationDoesNotDisableThePredictor() {
        val model = SileroPredictor { _, _, cancelled ->
            if (cancelled()) throw CancellationException()
            mapOf(0 to "зам+ок")
        }
        val accent = accent(model)
        assertThrows(CancellationException::class.java) {
            accent.annotate(PronunciationInput("замок", isCancelled = { true }))
        }
        assertEquals("зам+ок", accent.processAll("замок"))
    }

    @Test fun wordPieceAndPhraseRulesUseOnlyTheSelectedOccurrence() {
        val vocab = listOf("[UNK]", "[CLS]", "[SEP]", "[HOMO]", "[/HOMO]", "Наш", "зам", "##ок", ".")
        val solver = SileroContext { vocab.indexOf(it).takeIf { id -> id >= 0 }?.toLong() }
        val entry = Homograph("з+амок зам+ок", listOf("зам+ок" to "кодовый #"))
        fun predict(sentence: String) = solver.resolve(sentence, sentence.indexOf("замок"), "замок", entry) {
            assertArrayEquals(longArrayOf(1, 5, 3, 6, 7, 4, 8, 2), it)
            -1f
        }
        assertEquals("зам+ок", predict("Кодовый замок."))
        assertEquals("з+амок", predict("Наш замок."))
        assertEquals("з+амок", predict("Наш замок. Второй замок."))
    }

    @Test fun earlierMatchingPhraseWinsEvenIfListedAfterTheOtherMeaning() {
        val entry = Homograph(null, listOf("б+ерегу" to "# реки", "берег+у" to "другом #"))
        val form = SileroContext { null }.resolve("На другом берегу реки.", 10, "берегу", entry) {
            error("Phrase should resolve without inference")
        }
        assertEquals("берег+у", form)
    }

    @Test fun conjunctionSeparatesConflictingCluesEvenBesideAuthorStress() {
        val entry = Homograph(null, listOf("зам+ок" to "навесной #", "з+амок" to "# и навесной"))
        val sentence = "Старинный з+амок и навесной замок."
        val solver = SileroContext { null }
        assertEquals("зам+ок", solver.resolve(sentence, sentence.lastIndexOf("замок"), "замок", entry) { error("Unexpected inference") })
        val both = sentence.replace("+", "")
        assertNull(solver.resolve(both, both.indexOf("замок"), "замок", entry) { error("Unexpected inference") })
    }

    @Test fun pluralSubjectsAndLocationCluesRespectExplicitStressAndOverrides() {
        val model = SileroPredictor { _, words, _ ->
            words.mapValues { (_, word) -> when (word) {
                "все" -> "вс+ё"
                "плачу" -> "плач+у"
                else -> word
            } }
        }
        val reader = accent(model)
        assertEquals("Вс+е вокруг уже спали.", reader.processAll("Все вокруг уже спали."))
        assertEquals("Он ещё ждал, а вс+е уже ушли.", reader.processAll("Он ещё ждал, а все уже ушли."))
        assertEquals("Они вс+ё ещё спали.", reader.processAll("Они все ещё спали."))
        assertEquals("Она вс+ё ещё спала.", reader.processAll("Она все ещё спала."))
        assertEquals("Я пл+ачу за закрытой дверью.", reader.processAll("Я плачу за закрытой дверью."))
        assertEquals("Я плач+у за билет.", reader.processAll("Я плачу за билет."))
        assertEquals("Вс+ё ещё спали.", reader.processAll("Вс+ё ещё спали."))
        val rules = object : PronunciationOverrides {
            override val revision = 1L
            override fun lookup(bookId: Long?, word: String) = if (word == "Все") "Вс+ё" else null
        }
        assertEquals("Вс+ё ещё спали.", accent(model, rules).processAll("Все ещё спали."))
    }

    @Test fun timeAndRiverBankHintsPreserveExplicitStressAndOtherMeanings() {
        val model = SileroPredictor { _, words, _ ->
            words.mapValues { (_, word) -> when (word) {
                "уже" -> "+уже"
                "берегу" -> "берег+у"
                else -> word
            } }
        }
        val reader = accent(model)
        assertEquals("Всё уж+е позади.", reader.processAll("Всё уже позади."))
        assertEquals("Тропа всё +уже и +уже.", reader.processAll("Тропа всё уже и уже."))
        assertEquals("Всё +уже позади.", reader.processAll("Всё +уже позади."))
        assertEquals("На этом берегу.", reader.processAll("На этом берегу."))
        assertEquals("На другом берег+у.", reader.processAll("На другом берегу."))
        assertEquals("На этом берег+у.", reader.processAll("На этом берег+у."))
        val rules = object : PronunciationOverrides {
            override val revision = 1L
            override fun lookup(bookId: Long?, word: String) = if (word == "берегу") "берег+у" else null
        }
        assertEquals("На этом берег+у.", accent(model, rules).processAll("На этом берегу."))
    }

    @Test fun drinkingWaterIsDistinctFromPluralWatersAndRespectsAuthorAndBookStress() {
        val model = SileroPredictor { _, words, _ ->
            words.mapValues { (_, word) -> if (word == "воды") "в+оды" else word }
        }
        val reader = accent(model)
        assertEquals("Налей-ка мне вод+ы.", reader.processAll("Налей-ка мне воды."))
        assertEquals("Хочешь вод+ы?", reader.processAll("Хочешь воды?"))
        assertEquals("Я в+ыпил вод+ы.", reader.processAll("Я в+ыпил воды."))
        assertEquals("вод+ы.", reader.annotate(PronunciationInput("воды.", before = "Подайте нам")))
        assertEquals("Тихие в+оды реки.", reader.processAll("Тихие воды реки."))
        assertEquals("Дай мне в+оды.", reader.processAll("Дай мне в+оды."))
        val rules = object : PronunciationOverrides {
            override val revision = 1L
            override fun lookup(bookId: Long?, word: String) = if (bookId == 1L && word == "воды") "в+оды" else null
        }
        assertEquals("Дай в+оды.", accent(model, rules).annotate(PronunciationInput("Дай воды.", bookId = 1L)))
    }

    @Test fun yoFollowsTheStressedVowelAndUncertainWordsFallBack() {
        val second = floatArrayOf(0.1f, 0.9f)
        val firstE = floatArrayOf(0.1f, 0.9f, 0f)
        val secondE = floatArrayOf(0.1f, 0f, 0.9f)
        assertEquals("бер+ёт", SileroStress.wordForm("берет", second, secondE))
        assertEquals("бер+ет", SileroStress.wordForm("берет", second, firstE))
        assertEquals("БЕР+ЁТ", SileroStress.restoreCase("БЕРЕТ", "бер+ёт"))
        assertNull(SileroStress.wordForm("берет", floatArrayOf(0.5f, 0.5f), secondE))
    }
}
