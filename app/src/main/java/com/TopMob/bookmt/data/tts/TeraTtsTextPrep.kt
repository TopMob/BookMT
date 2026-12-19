package com.TopMob.bookmt.data.tts

import com.TopMob.bookmt.domain.model.TextSegment
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

internal data class PreparedTeraText(
    val modelIds: LongArray,
    val durationIds: LongArray,
    val russianText: String?,
)

/** 65,536-entry codepoint-to-token-id table loaded from `unicode_indexer.bin`. */
internal class TeraUnicodeIndexer(private val table: IntArray) {
    init {
        require(table.size == TABLE_SIZE) { "unicode_indexer.bin must have $TABLE_SIZE entries" }
    }

    fun isSupported(ch: Char): Boolean {
        val decomposed = Normalizer.normalize(ch.toString(), Normalizer.Form.NFKD)
        if (decomposed.isEmpty()) return false
        for (i in decomposed.indices) {
            val code = decomposed[i].code
            if (code >= TABLE_SIZE || table[code] < 0) return false
        }
        return true
    }

    fun encode(nfkdText: String): LongArray {
        val ids = LongArray(nfkdText.length)
        var count = 0
        for (i in nfkdText.indices) {
            val code = nfkdText[i].code
            val token = if (code < TABLE_SIZE) table[code] else -1
            if (token >= 0) {
                ids[count++] = token.toLong()
            }
        }
        return if (count == ids.size) ids else ids.copyOf(count)
    }

    companion object {
        const val TABLE_SIZE = 65_536

        fun fromStream(input: InputStream): TeraUnicodeIndexer {
            val bytes = input.use { it.readBytes() }
            require(bytes.size == TABLE_SIZE * 4) { "Unexpected unicode_indexer.bin size: ${bytes.size}" }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val table = IntArray(TABLE_SIZE) { buf.getInt(it * 4) }
            return TeraUnicodeIndexer(table)
        }
    }
}

/**
 * Adaptation of `teratts.py` text preparation:
 * NFC -> spacing fixes -> strip unsupported chars -> Russian pronunciation -> language tag -> NFKD.
 */
internal object TeraTtsTextPrep {
    private val MULTIPLE_SPACES = Regex(" {2,}")
    private val ACUTE = Regex("""([аеёиоуыэюяАЕЁИОУЫЭЮЯ])\u0301""")
    private val NON_STRESS_PLUS = Regex("""\+(?![аеёиоуыэюяАЕЁИОУЫЭЮЯ])""")
    private val PUNCTUATION_RUN = Regex("""[!?.…]{2,}|…""")
    private val INLINE_DASH = Regex("""(?<=[\p{L}\d])\s*[—–]\s*(?=\p{L})""")
    private val PUNCT_NEEDS_SPACE = Regex("""[,.!?;:…](?=[^\s<])""")
    private val NUMBER_NEEDS_SPACE = Regex("""(?<=\d)(?=[A-Za-zА-Яа-яЁё])""")

    fun prepare(
        rawText: String,
        language: String,
        indexer: TeraUnicodeIndexer,
        accentizer: RussianPronunciation? = null,
        isCancelled: () -> Boolean = { false },
    ): PreparedTeraText? {
        val input = PronunciationInput(rawText, isCancelled = isCancelled)
        return encode(pronounce(input, language, indexer, accentizer), language, indexer)
    }

    fun prepareClauses(
        segment: TextSegment,
        normalized: SpeechTextNormalizer.NormalizedSpeech,
        bookId: Long?,
        indexer: TeraUnicodeIndexer,
        accentizer: RussianPronunciation,
        isCancelled: () -> Boolean = { false },
    ): List<SpeechClause> {
        val input = PronunciationInput(normalized.text, segment.contextBefore, segment.contextAfter, bookId, isCancelled)
        val text = pronounce(input, normalized.language, indexer, accentizer)
        return if (text.isEmpty()) emptyList() else teraClauses(text, segment.pauseAfterMs)
    }

    private fun pronounce(
        input: PronunciationInput,
        language: String,
        indexer: TeraUnicodeIndexer,
        accentizer: RussianPronunciation?,
    ): String {
        val trimmed = input.text.trim()
        if (trimmed.isEmpty()) return ""

        val langTag = if (language.lowercase().startsWith("en")) "en" else "ru"
        var text = Normalizer.normalize(trimmed, Normalizer.Form.NFC)
        text = text.replace("<", " ").replace(">", " ")
        if (langTag == "ru") {
            text = ACUTE.replace(text) { "+" + it.groupValues[1] }
            text = NON_STRESS_PLUS.replace(text, " ")
        }
        // Map unsupported punctuation before filtering it out of the model input.
        text = PUNCTUATION_RUN.replace(text) {
            when {
                '?' in it.value && '!' in it.value -> "?!"
                '?' in it.value -> "?"
                '!' in it.value -> "!"
                else -> "..."
            }
        }
        text = INLINE_DASH.replace(text, ", ")
        text = addPunctuationSpaces(text)
        text = NUMBER_NEEDS_SPACE.replace(text, " ")
        text = filterUnsupported(text, indexer).trim()
        if (text.isEmpty()) return ""

        if (langTag == "ru" && accentizer != null) {
            text = accentizer.annotate(input.copy(text = text))
            text = filterUnsupported(text, indexer).trim()
            if (text.isEmpty()) return ""
        }

        return MULTIPLE_SPACES.replace(text, " ")
    }

    fun encode(text: String, language: String, indexer: TeraUnicodeIndexer): PreparedTeraText? {
        if (text.isEmpty()) return null
        val langTag = if (language.lowercase().startsWith("en")) "en" else "ru"
        val tagged = "<$langTag>$text</$langTag>"
        val modelText = Normalizer.normalize(tagged, Normalizer.Form.NFKD)
        val durationText = modelText.replace("+", "")
        val modelIds = indexer.encode(modelText)
        val durationIds = indexer.encode(durationText)
        if (modelIds.isEmpty() || durationIds.isEmpty()) return null
        return PreparedTeraText(modelIds, durationIds, text.takeIf { langTag == "ru" })
    }

    internal fun addPunctuationSpaces(text: String): String =
        PUNCT_NEEDS_SPACE.replace(text) { match ->
            val p = match.value
            val idx = match.range.first
            val prev = if (idx > 0) text[idx - 1] else '\u0000'
            val next = if (idx + 1 < text.length) text[idx + 1] else '\u0000'
            if (next in "!?.,»”’)]" || ((p == "." || p == ",") && prev.isDigit() && next.isDigit())) p else "$p "
        }

    private fun filterUnsupported(text: String, indexer: TeraUnicodeIndexer): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (indexer.isSupported(ch)) sb.append(ch)
        }
        return sb.toString()
    }
}

/** Expanding dates and amounts can exceed the original source segment limit. */
internal fun teraClauses(text: String, finalPauseMs: Int): List<SpeechClause> {
    val result = mutableListOf<SpeechClause>()
    var start = 0
    while (text.length - start > 240) {
        var limit = start
        var spokenChars = 0
        while (limit < text.length && spokenChars < 240) {
            if (text[limit++] != '+') spokenChars++
        }
        if (limit == text.length) break
        val clause = (limit downTo start + 80).firstOrNull {
            text[it] == ' ' && text[it - 1] in ",;:!?"
        }
        val space = clause ?: text.lastIndexOf(' ', limit)
        val end = if (space > start) space else text.indexOf(' ', limit)
        if (end < 0) break
        val pause = when (text[end - 1]) {
            ';', ':', '!', '?' -> 220
            ',' -> 150
            else -> 100
        }
        result += SpeechClause(text.substring(start, end), pause)
        start = end + 1
    }
    result += SpeechClause(text.substring(start), finalPauseMs)
    return result
}
