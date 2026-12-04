package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.tts.TextAnalyzer
import kotlinx.coroutines.withContext

/**
 * Fast, fully on-device Layer-1 [TextAnalyzer] supporting both Russian dash-dialogues
 * (`— Привет, — сказала Анна, — как дела?`) and English/Russian quoted dialogues.
 *
 * Separates inline author attribution back to [SpeakerRole.NARRATOR], infers speaker gender from
 * gendered speech verbs, pronouns, nouns and common names, and uses active-scene alternation for
 * consecutive unattributed turns (falling back safely to [SpeakerRole.UNKNOWN_CHARACTER] when
 * uncertain).
 *
 * Guarantees: the concatenation of returned [TextSegment.text] exactly reconstructs the input, and
 * offsets are absolute (relative to [baseOffset]).
 */
class HeuristicTextAnalyzer(
    private val dispatchers: DispatcherProvider,
) : TextAnalyzer {

    private class SceneState {
        var lastDialogueRole: SpeakerRole? = null
        var hasFemale: Boolean = false
        var hasMale: Boolean = false
        var consecutiveDialogueTurns: Int = 0

        fun recordSpeaker(role: SpeakerRole) {
            if (role == SpeakerRole.FEMALE_CHARACTER) hasFemale = true
            if (role == SpeakerRole.MALE_CHARACTER) hasMale = true
            if (role != SpeakerRole.NARRATOR) {
                lastDialogueRole = role
                consecutiveDialogueTurns++
            }
        }

        fun recordNarrationParagraph(line: String) {
            consecutiveDialogueTurns = 0
            if (SCENE_BREAK.matches(line.trim())) {
                lastDialogueRole = null
                hasFemale = false
                hasMale = false
            }
        }

        fun inferAlternating(): SpeakerRole {
            if (consecutiveDialogueTurns <= 0 || !(hasFemale && hasMale)) {
                return SpeakerRole.UNKNOWN_CHARACTER
            }
            return when (lastDialogueRole) {
                SpeakerRole.FEMALE_CHARACTER -> SpeakerRole.MALE_CHARACTER
                SpeakerRole.MALE_CHARACTER -> SpeakerRole.FEMALE_CHARACTER
                else -> SpeakerRole.UNKNOWN_CHARACTER
            }
        }
    }

    override suspend fun analyze(text: String, baseOffset: Int): List<TextSegment> =
        withContext(dispatchers.default) {
            if (text.isEmpty()) return@withContext emptyList()

            val segments = mutableListOf<TextSegment>()
            val scene = SceneState()
            var lineStart = 0
            val n = text.length

            while (lineStart < n) {
                val nl = text.indexOf('\n', lineStart)
                val lineEnd = if (nl == -1) n else nl + 1
                val line = text.substring(lineStart, lineEnd)

                if (isDashDialogueLine(line)) {
                    parseDashDialogueLine(line, baseOffset + lineStart, text, lineStart, lineEnd, scene, segments)
                } else {
                    val hadDialogue = parseQuotedLine(line, baseOffset + lineStart, text, lineStart, scene, segments)
                    if (!hadDialogue && (line.any(Char::isLetter) || SCENE_BREAK.matches(line.trim()))) {
                        scene.recordNarrationParagraph(line)
                    }
                }
                lineStart = lineEnd
            }

            segments
        }

    private fun isDashDialogueLine(line: String): Boolean {
        var i = 0
        while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
        if (i >= line.length) return false
        val c = line[i]
        if (c == '—' || c == '–') return true
        if (c == '-' && i + 1 < line.length && line[i + 1] == ' ') return true
        return false
    }

    private fun parseDashDialogueLine(
        line: String,
        lineBaseOffset: Int,
        fullText: String,
        lineStartInFull: Int,
        lineEndInFull: Int,
        scene: SceneState,
        out: MutableList<TextSegment>,
    ) {
        // Look for inline author narration: punctuation + dash + space + lowercase letter.
        // Example: "— Привет, — сказала Анна, — как дела?"
        val authorMatch = INLINE_AUTHOR_START.find(line, startIndex = 1)
        if (authorMatch != null) {
            val speech1End = authorMatch.range.first + 1 // keep punctuation inside speech
            val authorStart = speech1End
            val speech2Match = INLINE_SPEECH_RESUME.find(line, startIndex = authorMatch.range.last + 1)

            val authorEnd = if (speech2Match != null) speech2Match.range.first + 1 else line.length
            val authorText = line.substring(authorStart, authorEnd)
            val (inferredRole, name) = inferFromContext(authorText)
            val role = if (inferredRole != SpeakerRole.UNKNOWN_CHARACTER) {
                inferredRole
            } else {
                scene.inferAlternating()
            }
            scene.recordSpeaker(role)

            if (speech1End > 0) {
                out += TextSegment(
                    text = line.substring(0, speech1End),
                    role = role,
                    startOffset = lineBaseOffset,
                    speakerName = name,
                )
            }
            if (authorEnd > authorStart) {
                out += TextSegment(
                    text = authorText,
                    role = SpeakerRole.NARRATOR,
                    startOffset = lineBaseOffset + authorStart,
                )
            }
            if (authorEnd < line.length) {
                out += TextSegment(
                    text = line.substring(authorEnd),
                    role = role,
                    startOffset = lineBaseOffset + authorEnd,
                    speakerName = name,
                )
            }
            return
        }

        // No inline author clause: check a narrow preceding narration window, then alternate in active scene.
        val beforeWindow = fullText.substring((lineStartInFull - WINDOW).coerceAtLeast(0), lineStartInFull)
        val afterWindow = fullText.substring(lineEndInFull, (lineEndInFull + WINDOW).coerceAtMost(fullText.length))
        val (beforeRole, beforeName) = if (beforeWindow.trimEnd().endsWith(':')) {
            inferFromContext(beforeWindow)
        } else {
            SpeakerRole.UNKNOWN_CHARACTER to null
        }

        val selfRole = inferFromSelfSpeech(line)
        val role = when {
            beforeRole != SpeakerRole.UNKNOWN_CHARACTER -> beforeRole
            selfRole != SpeakerRole.UNKNOWN_CHARACTER -> selfRole
            else -> {
                val alternating = scene.inferAlternating()
                if (alternating != SpeakerRole.UNKNOWN_CHARACTER) {
                    alternating
                } else {
                    val (afterRole, _) = if (!isDashDialogueLine(afterWindow.trimStart())) {
                        inferFromContext(afterWindow)
                    } else {
                        SpeakerRole.UNKNOWN_CHARACTER to null
                    }
                    afterRole
                }
            }
        }
        scene.recordSpeaker(role)
        out += TextSegment(
            text = line,
            role = role,
            startOffset = lineBaseOffset,
            speakerName = beforeName,
        )
    }

    private fun parseQuotedLine(
        line: String,
        lineBaseOffset: Int,
        fullText: String,
        lineStartInFull: Int,
        scene: SceneState,
        out: MutableList<TextSegment>,
    ): Boolean {
        var i = 0
        var narrationStart = 0
        var foundDialogue = false
        val n = line.length

        fun flushNarration(end: Int) {
            if (end > narrationStart) {
                out += TextSegment(
                    text = line.substring(narrationStart, end),
                    role = SpeakerRole.NARRATOR,
                    startOffset = lineBaseOffset + narrationStart,
                )
            }
        }

        while (i < n) {
            if (line[i] in OPEN_QUOTES) {
                val close = findClosingQuote(line, i + 1)
                val end = if (close == -1) n else close + 1
                flushNarration(i)
                foundDialogue = true
                val dialogueStartInFull = lineStartInFull + i
                val dialogueEndInFull = lineStartInFull + end
                val before = fullText.substring((dialogueStartInFull - WINDOW).coerceAtLeast(0), dialogueStartInFull)
                val after = fullText.substring(dialogueEndInFull, (dialogueEndInFull + WINDOW).coerceAtMost(fullText.length))
                val (inferredRole, name) = inferFromContext("$before $after")
                val quoted = line.substring(i, end)
                val role = when {
                    inferredRole != SpeakerRole.UNKNOWN_CHARACTER -> inferredRole
                    else -> inferFromSelfSpeech(quoted).takeIf { it != SpeakerRole.UNKNOWN_CHARACTER }
                        ?: scene.inferAlternating()
                }
                scene.recordSpeaker(role)
                out += TextSegment(
                    text = line.substring(i, end),
                    role = role,
                    startOffset = lineBaseOffset + i,
                    speakerName = name,
                )
                i = end
                narrationStart = end
            } else {
                i++
            }
        }
        flushNarration(n)
        return foundDialogue
    }

    private fun findClosingQuote(text: String, from: Int): Int {
        for (k in from until text.length) {
            if (text[k] in CLOSE_QUOTES) return k
        }
        return -1
    }

    /**
     * Infers speaker gender from first-person Russian self-references inside the utterance itself
     * (e.g. "— Я устала, прости." -> FEMALE, "— Я не хотел этого." -> MALE).
     */
    private fun inferFromSelfSpeech(speech: String): SpeakerRole {
        val tokens = WORD_TOKEN.findAll(speech).map { it.value.lowercase() }.toList()
        var female = 0
        var male = 0
        for (idx in tokens.indices) {
            if (tokens[idx] != "я") continue
            var next = idx + 1
            var skipped = 0
            while (next < tokens.size && skipped < 2 && tokens[next] in SELF_MODIFIERS) {
                next++
                skipped++
            }
            if (next >= tokens.size) continue
            val w = tokens[next]
            when {
                w in RU_SELF_FEMALE || (w.length >= 5 && (w.endsWith("лась") || w.endsWith("ала") || w.endsWith("ела") || w.endsWith("ила") || w.endsWith("ыла") || w.endsWith("ула"))) ->
                    female += 2
                w in RU_SELF_MALE || (w.length >= 5 && w.endsWith("лся")) ->
                    male += 2
            }
        }
        return when {
            female > male -> SpeakerRole.FEMALE_CHARACTER
            male > female -> SpeakerRole.MALE_CHARACTER
            else -> SpeakerRole.UNKNOWN_CHARACTER
        }
    }

    private fun inferFromContext(context: String): Pair<SpeakerRole, String?> {
        val enMatch = EN_ATTRIBUTION.find(context)
        val name = enMatch?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            ?: enMatch?.groupValues?.get(2)?.takeIf { it.isNotBlank() }
            ?: RU_CAPITALIZED_WORD.find(context)?.value

        val tokens = WORD_TOKEN.findAll(context).map { it.value.lowercase() }.toList()
        var femaleScore = 0
        var maleScore = 0

        for (token in tokens) {
            when (token) {
                in RU_FEMALE_VERBS -> femaleScore += 3
                in RU_MALE_VERBS -> maleScore += 3
                in FEMALE_CUES -> femaleScore += 2
                in MALE_CUES -> maleScore += 2
                in FEMALE_NAMES -> femaleScore += 2
                in MALE_NAMES -> maleScore += 2
            }
        }

        val role = when {
            femaleScore > maleScore -> SpeakerRole.FEMALE_CHARACTER
            maleScore > femaleScore -> SpeakerRole.MALE_CHARACTER
            else -> SpeakerRole.UNKNOWN_CHARACTER
        }
        return role to name?.replaceFirstChar { it.uppercase() }?.takeIf { it.isNotBlank() }
    }

    private companion object {
        const val WINDOW = 64
        val SCENE_BREAK = Regex("""^[*•—–\-~\s]{3,}$""")
        val SELF_MODIFIERS = setOf(
            "не", "уже", "же", "ведь", "просто", "так", "очень", "слишком", "совсем",
            "больше", "никогда", "всегда", "только", "даже", "тоже", "лишь", "всё", "все", "тут", "здесь",
        )
        val RU_SELF_FEMALE = setOf(
            "устала", "была", "могла", "смогла", "хотела", "захотела", "пошла", "пришла", "ушла",
            "сказала", "думала", "подумала", "знала", "видела", "слышала", "решила", "поняла",
            "забыла", "взяла", "дала", "ждала", "любила", "боялась", "надеялась", "пыталась",
            "старалась", "вернулась", "осталась", "готова", "рада", "сама", "должна", "уверена",
            "права", "виновата", "согласна", "счастлива", "одна", "жива", "больна", "здорова",
            "занята", "свободна", "вынуждена", "способна", "намерена", "благодарна",
        )
        val RU_SELF_MALE = setOf(
            "устал", "был", "мог", "смог", "хотел", "захотел", "пошёл", "пошел", "пришёл", "пришел",
            "ушёл", "ушел", "сказал", "думал", "подумал", "знал", "видел", "слышал", "решил", "понял",
            "забыл", "взял", "дал", "ждал", "любил", "боялся", "надеялся", "пытался", "старался",
            "вернулся", "остался", "готов", "рад", "сам", "должен", "уверен", "прав", "виноват",
            "согласен", "счастлив", "один", "жив", "болен", "здоров", "занят", "свободен",
            "вынужден", "способен", "намерен", "благодарен",
        )
        val OPEN_QUOTES = setOf('"', '“', '«')
        val CLOSE_QUOTES = setOf('"', '”', '»')

        // Matches ", — сказала" / "! — крикнул" / "? — спросила" where author clause starts lowercase.
        val INLINE_AUTHOR_START = Regex("""[,!?….][ \t]+[—–][ \t]+(?=[а-яёa-z])""")
        // Matches ", — " or ". — " inside an author clause resuming direct speech.
        val INLINE_SPEECH_RESUME = Regex("""[,:.!?][ \t]+[—–][ \t]+(?=[А-ЯЁа-яёA-Za-z«"„])""")

        val WORD_TOKEN = Regex("""[А-ЯЁа-яёA-Za-z]+""")
        val RU_CAPITALIZED_WORD = Regex("""(?<!^)(?<=[\s—–«"])[А-ЯЁ][а-яё]{2,}""")
        val EN_ATTRIBUTION = Regex("""\b([A-Z][a-z]+)\b\s+(?:said|asked|replied|whispered|shouted)|(?:said|asked|replied|whispered|shouted)\s+\b([A-Z][a-z]+)\b""")

        val RU_FEMALE_VERBS = setOf(
            "сказала", "ответила", "спросила", "крикнула", "прошептала", "шепнула",
            "подумала", "усмехнулась", "улыбнулась", "вздохнула", "добавила", "проговорила",
            "произнесла", "возразила", "перебила", "кивнула", "засмеялась", "воскликнула",
            "пробормотала", "заметила", "пояснила", "продолжила", "закричала", "выдохнула",
            "протянула", "буркнула", "фыркнула", "позвала", "призналась", "удивилась",
            "рассмеялась", "всхлипнула", "заплакала", "напомнила", "попросила", "предложила",
            "посоветовала", "решила", "повторила", "уточнила", "подтвердила", "согласилась",
            "отрезала", "бросила",
        )

        val RU_MALE_VERBS = setOf(
            "сказал", "ответил", "спросил", "крикнул", "прошептал", "шепнул",
            "подумал", "усмехнулся", "улыбнулся", "вздохнул", "добавил", "проговорил",
            "произнёс", "произнес", "возразил", "перебил", "кивнул", "засмеялся", "воскликнул",
            "пробормотал", "заметил", "пояснил", "продолжил", "закричал", "выдохнул",
            "протянул", "буркнул", "фыркнул", "позвал", "признался", "удивился",
            "рассмеялся", "напомнил", "попросил", "предложил", "посоветовал", "решил",
            "повторил", "уточнил", "подтвердил", "согласился", "отрезал", "бросил",
        )

        val FEMALE_CUES = setOf(
            // English
            "she", "her", "hers", "woman", "girl", "lady", "mrs", "miss", "mother", "queen", "princess", "sister",
            // Russian
            "она", "её", "ее", "ей", "девушка", "женщина", "мать", "мама", "сестра",
            "бабушка", "дочь", "жена", "дама", "девочка", "королева", "принцесса",
            "княжна", "графиня", "старуха", "хозяйка", "подруга",
        )

        val MALE_CUES = setOf(
            // English
            "he", "him", "his", "man", "boy", "mr", "sir", "father", "king", "prince", "brother",
            // Russian
            "он", "его", "ему", "мужчина", "парень", "старик", "отец", "папа", "брат",
            "дед", "сын", "муж", "мальчик", "король", "принц", "князь", "граф",
            "офицер", "солдат", "хозяин", "друг", "господин", "юноша",
        )

        val FEMALE_NAMES = setOf(
            "анна", "мария", "елена", "ольга", "татьяна", "наталья", "екатерина", "софья", "софия",
            "дарья", "ирина", "светлана", "марина", "юлия", "алиса", "виктория", "полина", "вера",
            "надежда", "любовь", "ксения", "анастасия", "варвара", "лидия", "галина", "валентина",
            "alice", "emma", "mary", "anna", "elena", "sarah", "claire", "kate", "jane", "emily",
        )

        val MALE_NAMES = setOf(
            "александр", "дмитрий", "максим", "сергей", "андрей", "алексей", "иван", "михаил",
            "николай", "владимир", "павел", "роман", "евгений", "виктор", "юрий", "олег",
            "игорь", "константин", "пётр", "петр", "борис", "василий", "григорий", "леонид",
            "фёдор", "федор", "антон", "кирилл", "артём", "артем", "денис", "егор", "илья",
            "john", "james", "alex", "david", "michael", "robert", "peter", "paul", "mark", "tom",
        )
    }
}
