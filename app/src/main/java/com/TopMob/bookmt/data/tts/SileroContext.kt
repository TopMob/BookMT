package com.TopMob.bookmt.data.tts

internal data class Homograph(val forms: String?, val phrases: List<Pair<String, String>>)

internal class SileroContext(private val tokenId: (String) -> Long?) {
    fun resolve(
        window: String,
        start: Int,
        word: String,
        entry: Homograph,
        predict: (LongArray) -> Float,
    ): String? {
        val end = start + word.length
        val before = window.substring(maxOf(0, start - 300), start).replace("+", "")
        val after = window.substring(end, minOf(window.length, end + 300)).replace("+", "")
        val previous = TOKEN.findAll(before).lastOrNull { it.value.equals(word, true) }
        val next = TOKEN.findAll(after).firstOrNull { it.value.equals(word, true) }
        val prefix = previous?.let {
            val between = before.substring(it.range.last + 1)
            val cut = between.indexOfLast { c -> c in CLAUSE_BREAKS }
            if (cut >= 0) between.substring(cut + 1)
            else CONJUNCTION.findAll(between).lastOrNull()?.let { match -> between.substring(match.range.last + 1) }
        } ?: before
        val suffix = next?.let {
            val between = after.substring(0, it.range.first)
            val cut = between.indexOfFirst { c -> c in CLAUSE_BREAKS }
            if (cut >= 0) between.substring(0, cut + 1)
            else CONJUNCTION.find(between)?.let { match -> between.substring(0, match.range.first) }
        } ?: after
        val left = clean(prefix).trimStart(' ', '.', ',', '!', '?', '-')
            .lowercase().replaceFirstChar { it.uppercaseChar() }.takeLast(150)
        val right = clean(suffix).let {
            if (it.isEmpty()) "" else it.first() + it.drop(1).lowercase() + if (it.last() in ".!?") "" else "."
        }.take(150)
        if (entry.phrases.isNotEmpty()) {
            val marked = "$left # $right".lowercase()
            val marker = left.length + 1
            var earliest = Int.MAX_VALUE
            var selected: String? = null
            for ((form, literal) in entry.phrases) {
                val offset = marker - literal.indexOf('#')
                if (offset < earliest && marked.startsWith(literal, offset) && boundary(marked.getOrNull(offset - 1)) &&
                    boundary(marked.getOrNull(offset + literal.length))) {
                    earliest = offset
                    selected = form
                }
            }
            if (selected != null) return selected
        }
        val forms = entry.forms ?: return null
        val ids = mutableListOf(required("[CLS]"))
        appendTokens(left, ids)
        ids += required("[HOMO]")
        appendTokens(word, ids)
        ids += required("[/HOMO]")
        appendTokens(right, ids)
        ids += required("[SEP]")
        val logit = predict(ids.toLongArray())
        if (!logit.isFinite()) return null
        return if (logit > 0) forms.substringAfter(' ') else forms.substringBefore(' ')
    }

    private fun boundary(ch: Char?) = ch == null || (ch != '-' && !RuAccent.isCyrillic(ch))

    private fun required(token: String) = requireNotNull(tokenId(token))

    private fun appendTokens(text: String, result: MutableList<Long>) {
        for (match in TOKEN.findAll(text)) {
            val word = match.value
            val base = result.size
            var start = 0
            while (start < word.length) {
                var end = minOf(start + 23, word.length)
                var id: Long? = null
                while (word.length <= 100 && end > start) {
                    val piece = word.substring(start, end)
                    id = tokenId(if (start == 0) piece else "##$piece")
                    if (id != null) break
                    end--
                }
                if (id == null) {
                    result.subList(base, result.size).clear()
                    result += required("[UNK]")
                    break
                }
                result += id
                start = end
            }
        }
    }

    private fun clean(raw: String): String {
        val stripped = EXTRA.replace(raw, "")
        val spaced = BEFORE_PUNCT.replace(DASH.replace(stripped, " - "), "$1")
        val simple = REPEATED.replace(spaced, "$1")
        return SPACES.replace(AFTER_PUNCT.replace(simple, "$1 "), " ").trim()
    }

    companion object {
        private const val CLAUSE_BREAKS = ".,!?;:"
        private val CONJUNCTION = Regex("""\s+(?:и|или|либо|но|а)\s+""", RegexOption.IGNORE_CASE)
        private val EXTRA = Regex("""[^a-zA-Zа-яА-ЯёЁ0-9\s.!?,\-]""")
        private val DASH = Regex("-{2,}")
        private val BEFORE_PUNCT = Regex("""\s+([.,!?])""")
        private val REPEATED = Regex("""([.!?,])\1+""")
        private val AFTER_PUNCT = Regex("""([.,!?])(?=\S)""")
        private val SPACES = Regex("""\s+""")
        private val TOKEN = Regex("""[a-zA-Zа-яА-ЯёЁ0-9]+|[.,!?\-]""")
    }
}
