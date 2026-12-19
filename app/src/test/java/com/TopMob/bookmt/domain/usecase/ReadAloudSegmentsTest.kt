package com.TopMob.bookmt.domain.usecase

import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.tts.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ReadAloudSegmentsTest {
    @Test fun shortSentencesCanShareIntonationOnlyWithinTheSameParagraph() = runTest {
        val text = "Снег перестал. Стемнело.\nЛуна взошла. — Видишь? Да... Потом."
        val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
        val engine = CaptureEngine()
        val reader = ReadAloudUseCase(engine)
        reader.start(content, 0)
        assertEquals(SpeechLink.SENTENCE, engine.segments.first().linkToNext)
        assertTrue(engine.segments.drop(1).all { it.linkToNext == SpeechLink.NONE })
        val next = text.indexOf("Стемнело")
        assertEquals(next, reader.adjacentPhraseOffset(content, 0, 1))
        engine.segments.clear()
        reader.start(content, next)
        assertEquals("Стемнело.", engine.segments.first().text)
    }

    @Test fun verseWithEllipsisOrEmphaticEndingsRetainsRhythmAndStanzaBreaks() = runTest {
        for (ending in listOf("…", "...", "?!", "?..")) {
            val text = "За речкой гаснут фонари,\nНесёт туман издалека$ending\n" +
                "И до рассвета, до зари\nМолчит уснувшая река.\n\nНовая строфа."
            val engine = CaptureEngine()
            val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
            ReadAloudUseCase(engine).start(content, 0, 220, 550)
            assertEquals(listOf(165, 220, 165, 550, 550), engine.segments.map { it.pauseAfterMs })
            engine.segments.forEach { assertEquals(it.text, text.substring(it.startOffset, it.endOffset)) }
        }
    }

    @Test fun firstPersonAttributionEndsBeforeTheNextQuestionWithoutSplittingInitials() = runTest {
        val text = "— Налей мне воды, — попросил я. — Из колодца?"
        val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
        val engine = CaptureEngine()
        val reader = ReadAloudUseCase(engine)
        reader.start(content, 0, 220, 550)
        assertEquals(listOf("— Налей мне воды, — попросил я.", "— Из колодца?"), engine.segments.map { it.text })
        assertEquals(listOf(220, 550), engine.segments.map { it.pauseAfterMs })
        assertEquals(text.indexOf("— Из"), reader.adjacentPhraseOffset(content, 0, 1))
        val initials = "Я. И. Перельман. Введение."
        assertEquals(initials.indexOf(" Введение"), speechBoundary(initials, 0))
    }

    @Test fun verseKeepsLineRhythmWithoutChangingOffsetsOrPausesBetweenStanzas() = runTest {
        val text = "Вдали погас последний свет,\nНад речкой тает тихий след.\n" +
            "Скрипит калитка у моста,\nИ снова улица пуста.\n\n— Ты здесь?\n— Конечно!"
        for (multi in listOf(false, true)) {
            val engine = CaptureEngine()
            val analyzer = com.TopMob.bookmt.data.tts.HeuristicTextAnalyzer(com.TopMob.bookmt.util.TestDispatcherProvider())
            val reader = ReadAloudUseCase(engine, analyzer)
            val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
            reader.start(content, 0, 200, 600, multi)
            val lines = engine.segments
            assertEquals(listOf(SpeechLink.VERSE, SpeechLink.NONE, SpeechLink.VERSE, SpeechLink.NONE),
                lines.take(4).map { it.linkToNext })
            assertEquals(listOf(150, 200, 150, 600), lines.take(4).map { it.pauseAfterMs })
            assertEquals(text.indexOf("Над"), reader.adjacentPhraseOffset(content, 0, 1, multi))
            lines.forEach { assertEquals(it.text, text.substring(it.startOffset, it.endOffset)) }
        }
    }

    @Test fun hesitationsStayTogetherAndARealSentenceEndStillAllowsSeeking() = runTest {
        assertEquals(4, speechBoundary("Я... Потом скажу.", 0))
        assertEquals(2, speechBoundary("Я… Потом скажу.", 0))
        val text = "Ты правда вернёшься?.. Я… я не знаю... что сказать. Подожди… Потом."
        val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
        val engine = CaptureEngine()
        val reader = ReadAloudUseCase(engine)
        reader.start(content, 0, 200, 600)
        assertEquals(listOf("Ты правда вернёшься?..", "Я… я не знаю... что сказать.", "Подожди…", "Потом."),
            engine.segments.map { it.text })
        assertEquals(listOf(200, 200, 300, 600), engine.segments.map { it.pauseAfterMs })
        assertEquals(text.indexOf("Подожди"), reader.adjacentPhraseOffset(content, text.indexOf("Я…"), 1))
    }

    @Test fun neighboringWordsSurviveLongSentenceSplitsAndSeekingWithoutChangingSpokenRanges() = runTest {
        val text = "слово ".repeat(38) + "дверной замок сломался. Следующая фраза."
        val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
        val engine = CaptureEngine()
        val reader = ReadAloudUseCase(engine)
        reader.start(content, 0)
        val (left, right, last) = engine.segments
        assertEquals("замок сломался", left.contextAfter)
        assertTrue(right.contextBefore.endsWith("дверной"))
        assertTrue(right.contextBefore.length <= 96)
        assertEquals("", right.contextAfter)
        assertEquals("", last.contextBefore)
        assertEquals(text.indexOf("замок"), right.startOffset)
        engine.segments.forEach { assertEquals(it.text, text.substring(it.startOffset, it.endOffset)) }
        engine.segments.clear()
        reader.start(content, right.startOffset)
        assertEquals(right, engine.segments.first())
    }

    @Test fun laterChaptersAndStorageBlocksKeepAbsoluteSourceRanges() = runTest {
        val first = "Первое предложение.\n"
        val second = "Второе\u00AD предложение!\nТретий абзац."
        val chapters = listOf(Chapter(0, "", first, 0),
            Chapter(1, "", second, first.length, sourceId = "chapter:0", sourceOffset = first.length))
        val content = BookContent("Book", null, chapters, TableOfContents.EMPTY)
        val engine = CaptureEngine()
        ReadAloudUseCase(engine).start(content, first.length)
        val text = first + second
        assertTrue(engine.segments.size >= 2)
        engine.segments.forEach {
            assertTrue(it.endOffset > it.startOffset)
            assertEquals(it.text, text.substring(it.startOffset, it.endOffset).replace("\u00AD", ""))
        }
        assertEquals(first.length, engine.segments.first().startOffset)
        assertEquals(text.length, engine.segments.last().endOffset)
    }

    @Test fun phrasesKeepOriginalOffsetsAndDistinctParagraphPauses() = runTest {
        val text = "Первое предложение. Второе предложение!\nСледующий абзац."
        val engine = CaptureEngine()
        val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
        ReadAloudUseCase(engine).start(content, 0, 200, 600)
        assertEquals(listOf("Первое предложение.", "Второе предложение!", "Следующий абзац."), engine.segments.map { it.text })
        assertEquals(listOf(200, 600, 600), engine.segments.map { it.pauseAfterMs })
        engine.segments.forEach { assertEquals(it.text, text.substring(it.startOffset, it.endOffset)) }
    }
    @Test fun decimalsAndInitialsStayInTheSamePhrase() {
        val text = "А. С. Пушкин жил в г. Москве. Значение равно 3.14. Конец."
        assertEquals(text.indexOf(" Значение"), speechBoundary(text, 0))
        val start = text.indexOf("Значение")
        assertEquals(text.indexOf(" Конец"), speechBoundary(text, start))
    }

    @Test fun longSentenceBreaksAtClausePunctuationBeforeArbitrarySpace() {
        val firstClause = "Это очень длинная первая часть сложного предложения без единой точки в середине,"
        val secondClause = " а затем идёт вторая часть которая специально растянута чтобы превысить лимит"
        val text = firstClause + secondClause
        val boundary = speechBoundary(text, 0, limit = 110)
        assertEquals(firstClause.length, boundary)
    }

    @Test fun multiVoiceModeEmitsSpeakerRolesWithPreservedSourceOffsets() = runTest {
        val text = "— Привет, — сказала Анна, — как дела?\n— Отлично! — ответил Максим."
        val engine = CaptureEngine()
        val analyzer = com.TopMob.bookmt.data.tts.HeuristicTextAnalyzer(com.TopMob.bookmt.util.TestDispatcherProvider())
        val content = BookContent("Book", null, listOf(Chapter(0, "", text, 0)), TableOfContents.EMPTY)
        ReadAloudUseCase(engine, analyzer).start(content, 0, 200, 600, multiVoice = true)
        assertTrue(engine.segments.any { it.role == SpeakerRole.FEMALE_CHARACTER })
        assertTrue(engine.segments.any { it.role == SpeakerRole.MALE_CHARACTER })
        assertTrue(engine.segments.any { it.role == SpeakerRole.NARRATOR })
        engine.segments.forEach {
            assertEquals(it.text, text.substring(it.startOffset, it.endOffset))
        }
    }
    private class CaptureEngine : TtsEngine {
        override val state = MutableStateFlow(TtsPlaybackState())
        val segments = mutableListOf<TextSegment>()
        override suspend fun prepare(assignment: VoiceAssignment, bookId: Long?) { }
        override suspend fun availableVoices() = emptyList<VoiceProfile>()
        override suspend fun speak(segments: List<TextSegment>) { this.segments += segments }
        override suspend fun speak(segments: Flow<TextSegment>) { segments.collect { this.segments += it } }
        override fun pause() { }; override fun resume() { }; override fun stop() { }; override fun release() { }
    }
}
