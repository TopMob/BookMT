package com.TopMob.bookmt.data.tts

/**
 * Local, deterministic text normalizer for TTS synthesis.
 *
 * Cleans book markup artifacts (footnotes, soft hyphens, broken lines), detects the spoken
 * language ("ru" vs "en"), and expands abbreviations, symbols, Roman numerals and numbers into
 * pronounceable words so neural TTS models do not skip or misread them.
 *
 * Runs strictly on the synthesized copy; source offsets in [com.TopMob.bookmt.domain.model.TextSegment]
 * remain untouched.
 */
object SpeechTextNormalizer {

    data class NormalizedSpeech(
        val text: String,
        val language: String,
    )

    fun normalize(raw: String): NormalizedSpeech {
        val language = detectLanguage(raw)
        var text = raw
            .replace('\uFFFC', ' ')
            .replace("\u00AD", "")
            .replace("\u200B", "")
            .replace('\u2010', '-')
            .replace('\u2011', '-')
            .replace(FOOTNOTE_BRACKETS, "")
            .replace(STRAY_MARKERS, "")
            .replace(WHITESPACE, " ")
            .trim()

        if (text.isEmpty()) return NormalizedSpeech("", language)

        if (language == "ru") {
            text = normalizeRussian(text)
        } else {
            text = normalizeEnglish(text)
        }

        text = text
            .replace(MULTI_DASH, " — ")
            .replace(WHITESPACE, " ")
            .trim()

        return NormalizedSpeech(text, language)
    }

    fun detectLanguage(text: String): String {
        var cyrillic = 0
        var latin = 0
        for (c in text) {
            when {
                c in '\u0400'..'\u04FF' -> cyrillic++
                c in 'A'..'Z' || c in 'a'..'z' -> latin++
            }
        }
        return if (cyrillic == 0 && latin > 0) "en" else "ru"
    }

    private fun normalizeRussian(input: String): String {
        var text = INITIALS.replace(input) {
            it.groupValues.drop(1).joinToString(" ", postfix = " ") { letter -> LETTER_NAMES[letter] ?: letter }
        }
        text = GROUPED_NUMBER.replace(text) { it.value.filter(Char::isDigit) }
        text = POSITIVE_NUMBER.replace(text, "плюс ")
        text = DATE.replace(text) { match ->
            val day = match.groupValues[1].toInt()
            val month = match.groupValues[2].toInt()
            val year = match.groupValues[3].toInt()
            if (day !in 1..31 || month !in 1..12) return@replace match.value
            val stem = ordinalStem(day)
            val date = stem + if (stem.endsWith("треть")) "е" else "ое"
            "$date " + MONTHS[month - 1] + " " + yearForm(year, false) + " года"
        }
        text = TIME.replace(text) {
            val minutes = it.groupValues[2].toLong()
            val suffix = if (minutes < 10) "ноль " else ""
            numberToRussian(it.groupValues[1].toLong()) + " " + suffix + numberToRussian(minutes)
        }
        text = YEAR_IN.replace(text) {
            it.groupValues[1] + " " + yearForm(it.groupValues[2].toInt(), true) + " году" + terminalPeriod(text, it)
        }
        text = RUBLES.replace(text) {
            val n = it.groupValues[1].toLong()
            numberToRussian(n) + " " + pluralRu(n, "рубль", "рубля", "рублей") + terminalPeriod(text, it)
        }
        text = FEMININE_COUNT.replace(text) {
            feminineNumber(it.groupValues[1].toLong()) + " " + it.groupValues[2]
        }
        for ((pattern, replacement) in RU_ABBREVIATIONS) {
            text = pattern.replace(text) { match ->
                replacement.replace("$1", match.groupValues.getOrNull(1).orEmpty()) + terminalPeriod(text, match)
            }
        }
        text = RU_ROMAN_CONTEXT.replace(text) { match ->
            val prefix = match.groupValues[1]
            val roman = match.groupValues[2]
            val number = romanToInt(roman)
            if (number != null) "$prefix ${numberToRussian(number)}" else match.value
        }
        text = DECIMAL_NUMBER.replace(text) { match ->
            val whole = match.groupValues[1].toLong()
            val digits = match.groupValues[2]
            val part = digits.toLong()
            val unit = listOf("десят", "сот", "тысячн")[digits.length - 1]
            val ending = pluralRu(part, "ая", "ых", "ых")
            val percent = if (match.value.endsWith('%')) " процента" else ""
            feminineNumber(whole) + pluralRu(whole, " целая ", " целых ", " целых ") +
                feminineNumber(part) + " $unit$ending$percent"
        }
        text = RU_PERCENT.replace(text) { match ->
            val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
            "${numberToRussian(n)} ${pluralRu(n, "процент", "процента", "процентов")}"
        }
        text = RU_NUMBER_SIGN.replace(text) { match ->
            val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
            "номер ${numberToRussian(n)}"
        }
        text = CURRENCY_RUB.replace(text) { match ->
            val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
            "${numberToRussian(n)} ${pluralRu(n, "рубль", "рубля", "рублей")}"
        }
        text = CURRENCY_USD.replace(text) { match ->
            val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
            "${numberToRussian(n)} ${pluralRu(n, "доллар", "доллара", "долларов")}"
        }
        text = CURRENCY_EUR.replace(text) { match ->
            val n = match.groupValues[1].toLongOrNull() ?: return@replace match.value
            "${numberToRussian(n)} евро"
        }
        text = PLAIN_INTEGER.replace(text) { match ->
            val n = match.value.toLongOrNull() ?: return@replace match.value
            if (n in 0L..999_999_999L) numberToRussian(n) else match.value
        }
        return text
    }

    private fun terminalPeriod(text: String, match: MatchResult): String {
        if (!match.value.endsWith('.')) return ""
        val next = text.substring(match.range.last + 1).trimStart().firstOrNull()
        return if (next == null || next.isUpperCase()) "." else ""
    }

    private fun feminineNumber(n: Long): String {
        val words = numberToRussian(n)
        if (n % 100 in 11L..19L) return words
        return when (n % 10) {
            1L -> words.removeSuffix("один") + "одна"
            2L -> words.removeSuffix("два") + "две"
            else -> words
        }
    }

    private fun ordinalStem(n: Int): String {
        val unit = when {
            n % 100 in 11..19 -> n % 100
            n % 10 != 0 -> n % 10
            n % 100 != 0 -> n % 100
            else -> n
        }
        val stem = when (unit) {
            in 1..19 -> ORDINALS[unit - 1]
            20 -> "двадцат"
            30 -> "тридцат"
            40 -> "сороков"
            90 -> "девяност"
            in 50..80 -> listOf("пятидесят", "шестидесят", "семидесят", "восьмидесят")[unit / 10 - 5]
            else -> HUNDRED_ORDINALS[unit / 100 - 1] + "сот"
        }
        return if (n == unit) stem else numberToRussian((n - unit).toLong()) + " " + stem
    }

    private fun yearForm(year: Int, locative: Boolean): String {
        val rest = year % 1000
        val stem = if (rest == 0) {
            if (year == 1000) "тысячн" else "двухтысячн"
        } else {
            (if (year < 2000) "тысяча " else "две тысячи ") + ordinalStem(rest)
        }
        val soft = stem.endsWith("треть")
        return stem + when {
            locative -> if (soft) "ем" else "ом"
            soft -> "его"
            else -> "ого"
        }
    }

    private val ORDINALS = listOf("перв", "втор", "треть", "четвёрт", "пят", "шест", "седьм", "восьм",
        "девят", "десят", "одиннадцат", "двенадцат", "тринадцат", "четырнадцат", "пятнадцат",
        "шестнадцат", "семнадцат", "восемнадцат", "девятнадцат")
    private val HUNDRED_ORDINALS = listOf("", "двух", "трёх", "четырёх", "пяти", "шести", "семи", "восьми", "девяти")
    private val MONTHS = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля",
        "августа", "сентября", "октября", "ноября", "декабря")

    private fun normalizeEnglish(input: String): String {
        var text = input
        for ((pattern, replacement) in EN_ABBREVIATIONS) {
            text = pattern.replace(text, replacement)
        }
        text = EN_PERCENT.replace(text) { "${it.groupValues[1]} percent" }
        return text
    }

    internal fun romanToInt(roman: String): Long? {
        if (roman.isEmpty() || roman.length > 8) return null
        val values = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100)
        var total = 0
        var prev = 0
        for (i in roman.lastIndex downTo 0) {
            val v = values[roman[i]] ?: return null
            if (v < prev) total -= v else { total += v; prev = v }
        }
        return total.takeIf { it in 1..399 }?.toLong()
    }

    internal fun numberToRussian(value: Long): String {
        if (value == 0L) return "ноль"
        if (value < 0L) return "минус ${numberToRussian(-value)}"
        val parts = mutableListOf<String>()
        val millions = (value / 1_000_000L).toInt()
        val thousands = ((value % 1_000_000L) / 1_000L).toInt()
        val remainder = (value % 1_000L).toInt()

        if (millions > 0) {
            parts += tripletToRussian(millions, feminine = false)
            parts += pluralRu(millions.toLong(), "миллион", "миллиона", "миллионов")
        }
        if (thousands > 0) {
            parts += tripletToRussian(thousands, feminine = true)
            parts += pluralRu(thousands.toLong(), "тысяча", "тысячи", "тысяч")
        }
        if (remainder > 0) {
            parts += tripletToRussian(remainder, feminine = false)
        }
        return parts.joinToString(" ")
    }

    private fun tripletToRussian(n: Int, feminine: Boolean): String {
        val parts = mutableListOf<String>()
        val h = n / 100
        val t = (n % 100) / 10
        val u = n % 10
        if (h > 0) parts += RU_HUNDREDS[h]
        if (t == 1) {
            parts += RU_TEENS[u]
        } else {
            if (t > 1) parts += RU_TENS[t]
            if (u > 0) parts += if (feminine) RU_UNITS_FEM[u] else RU_UNITS_MASC[u]
        }
        return parts.joinToString(" ")
    }

    private fun pluralRu(n: Long, one: String, few: String, many: String): String {
        val mod100 = (n % 100).toInt()
        val mod10 = (n % 10).toInt()
        return when {
            mod100 in 11..19 -> many
            mod10 == 1 -> one
            mod10 in 2..4 -> few
            else -> many
        }
    }

    private val FOOTNOTE_BRACKETS = Regex("""\[\d{1,4}]""")
    private val STRAY_MARKERS = Regex("""[*†‡§]""")
    private val WHITESPACE = Regex("""[\s\u00a0\u202f]+""")
    private val MULTI_DASH = Regex("""\s*[—–]\s*""")
    private val INITIALS = Regex("""(?<!\p{L})([А-ЯЁ])\.\s*([А-ЯЁ])\.\s*(?=[А-ЯЁ][а-яё])""")
    private val LETTER_NAMES = mapOf(
        "Б" to "бэ", "В" to "вэ", "Г" to "гэ", "Д" to "дэ", "Ж" to "жэ", "З" to "зэ",
        "Й" to "и краткое", "К" to "ка", "Л" to "эль", "М" to "эм", "Н" to "эн", "П" to "пэ",
        "Р" to "эр", "С" to "эс", "Т" to "тэ", "Ф" to "эф", "Х" to "ха", "Ц" to "цэ",
        "Ч" to "че", "Ш" to "ша", "Щ" to "ща",
    )

    private val RU_ROMAN_CONTEXT = Regex("""(?<![А-ЯЁа-яё])(глава|часть|том|книга|век|века|веке|раздел|акт|сцена)\s+([IVXLC]+)\b""", RegexOption.IGNORE_CASE)
    private val RU_PERCENT = Regex("""(\d{1,9})\s*%""")
    private val RU_NUMBER_SIGN = Regex("""№\s*(\d{1,9})""")
    private val CURRENCY_RUB = Regex("""(\d{1,9})\s*₽""")
    private val CURRENCY_USD = Regex("""\$\s*(\d{1,9})""")
    private val CURRENCY_EUR = Regex("""€\s*(\d{1,9})""")
    private val DECIMAL_NUMBER = Regex("""\b(\d{1,6})[.,](\d{1,3})\b(?:\s*%)?""")
    private val DATE = Regex("""\b(\d{1,2})\.(\d{1,2})\.([12]\d{3})\b""")
    private val TIME = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")
    private val YEAR_IN = Regex("""(?<!\p{L})([Вв])\s+([12]\d{3})\s*г\.(?=\s|$|[,;!?)])""")
    private val RUBLES = Regex("""\b(\d{1,9})\s*руб\.(?=\s|$|[,;!?)])""", RegexOption.IGNORE_CASE)
    private val FEMININE_COUNT = Regex("""\b(\d{1,9})\s+(книг[аи]?|страниц[аы]?|минут[аы]?|секунд[аы]?)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val GROUPED_NUMBER = Regex("""\b\d{1,3}(?:[ \u00a0\u202f]\d{3}){1,2}\b""")
    private val POSITIVE_NUMBER = Regex("""\+(?=\d)""")
    private val PLAIN_INTEGER = Regex("""\b\d{1,9}\b""")
    private val EN_PERCENT = Regex("""(\d{1,9})\s*%""")

    private val RU_ABBREVIATIONS = listOf(
        Regex("""(?<![А-ЯЁа-яё])и\s+т\.\s*д\.""", RegexOption.IGNORE_CASE) to "и так далее",
        Regex("""(?<![А-ЯЁа-яё])и\s+т\.\s*п\.""", RegexOption.IGNORE_CASE) to "и тому подобное",
        Regex("""(?<![А-ЯЁа-яё])т\.\s*е\.""", RegexOption.IGNORE_CASE) to "то есть",
        Regex("""(?<![А-ЯЁа-яё])т\.\s*к\.""", RegexOption.IGNORE_CASE) to "так как",
        Regex("""(?<![А-ЯЁа-яё])т\.\s*н\.""", RegexOption.IGNORE_CASE) to "так называемый",
        Regex("""(?<![А-ЯЁа-яё])и\s+др\.""", RegexOption.IGNORE_CASE) to "и другие",
        Regex("""(?<![А-ЯЁа-яё])и\s+пр\.""", RegexOption.IGNORE_CASE) to "и прочие",
        Regex("""(?<![А-ЯЁа-яё])см\.(?=\s)""", RegexOption.IGNORE_CASE) to "смотри",
        Regex("""(?<![А-ЯЁа-яё])стр\.(?=\s)""", RegexOption.IGNORE_CASE) to "страница",
        Regex("""(?<![А-ЯЁа-яё])тыс\.(?=\s|$)""", RegexOption.IGNORE_CASE) to "тысяч",
        Regex("""(?<![А-ЯЁа-яё])млн\.?(?=\s|$)""", RegexOption.IGNORE_CASE) to "миллионов",
        Regex("""(?<![А-ЯЁа-яё])млрд\.?(?=\s|$)""", RegexOption.IGNORE_CASE) to "миллиардов",
        Regex("""(?<![А-ЯЁа-яё])руб\.(?=\s|$)""", RegexOption.IGNORE_CASE) to "рублей",
        Regex("""(?<![А-ЯЁа-яё])коп\.(?=\s|$)""", RegexOption.IGNORE_CASE) to "копеек",
        Regex("""(?<![А-ЯЁа-яё])проф\.(?=\s)""", RegexOption.IGNORE_CASE) to "профессор",
        Regex("""(?<![А-ЯЁа-яё])акад\.(?=\s)""", RegexOption.IGNORE_CASE) to "академик",
        Regex("""(?<![А-ЯЁа-яё])гг\.(?=\s|$)""", RegexOption.IGNORE_CASE) to "годов",
        Regex("""(\d{3,4})\s*г\.(?=\s|[,;!?)]|$)""", RegexOption.IGNORE_CASE) to "$1 года",
    )

    private val EN_ABBREVIATIONS = listOf(
        Regex("""\bMr\.""", RegexOption.IGNORE_CASE) to "Mister",
        Regex("""\bMrs\.""", RegexOption.IGNORE_CASE) to "Missus",
        Regex("""\bDr\.""", RegexOption.IGNORE_CASE) to "Doctor",
        Regex("""\betc\.""", RegexOption.IGNORE_CASE) to "et cetera",
    )

    private val RU_HUNDREDS = arrayOf("", "сто", "двести", "триста", "четыреста", "пятьсот", "шестьсот", "семьсот", "восемьсот", "девятьсот")
    private val RU_TENS = arrayOf("", "", "двадцать", "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят", "восемьдесят", "девяносто")
    private val RU_TEENS = arrayOf("десять", "одиннадцать", "двенадцать", "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать", "семнадцать", "восемнадцать", "девятнадцать")
    private val RU_UNITS_MASC = arrayOf("", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять")
    private val RU_UNITS_FEM = arrayOf("", "одна", "две", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять")
}
