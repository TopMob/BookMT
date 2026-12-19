package com.TopMob.bookmt.data.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtException
import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException
import java.util.logging.Logger
import kotlin.math.exp

/**
 * Offline Russian stress & `ё` annotator ported from RUAccent (MIT) for TeraTTSv2.
 *
 * Uses memory-mapped sorted binary dictionaries (`accents.bin` — 3.2M words, `yo_words.bin` — 85K words)
 * for near-zero heap usage and sub-millisecond lookups, plus the lightweight character-level neural
 * `nn_accent` ONNX model (0.8 MB) as fallback for unknown/out-of-vocabulary words (e.g. fantasy names).
 */
internal class RuAccent(
    private val accents: BinaryAccentTable,
    private val yoWords: BinaryStringMap,
    private val charAccentModel: CharAccentPredictor? = null,
    private val closeables: List<Closeable> = emptyList(),
    private val overrides: PronunciationOverrides? = null,
    private var silero: SileroPredictor? = null,
) : RussianPronunciation {
    override val revision: Long get() = overrides?.revision ?: 0L

    fun processAll(text: String): String = annotate(PronunciationInput(text))

    override fun annotate(input: PronunciationInput): String {
        val cleaned = ALLOWED_CHARS.replace(input.text, "")
        val prefix = if (input.before.isBlank()) "" else ALLOWED_CHARS.replace(input.before, "") + " "
        val suffix = if (input.after.isBlank()) "" else " " + ALLOWED_CHARS.replace(input.after, "")
        val window = prefix + cleaned + suffix
        val selected = mutableMapOf<Int, String>()
        val pending = mutableMapOf<Int, String>()
        for (match in WORD_PATTERN.findAll(cleaned)) {
            val word = match.value
            if ('+' in word) continue
            val start = prefix.length + match.range.first
            val override = input.bookId?.let { overrides?.lookup(it, word) } ?: overrides?.lookup(null, word)
                ?: unambiguousForm(window, word, start)
            if (override != null) selected[start] = override
            else if (silero != null && word.length <= MAX_WORD_LENGTH && word.all(::isCyrillic)) {
                pending[start] = word
            }
        }
        if (pending.isNotEmpty()) selected.putAll(predict(window, pending, input.isCancelled))
        return WORD_PATTERN.replace(cleaned) { match ->
            val word = match.value
            if ('+' in word) return@replace word
            val start = prefix.length + match.range.first
            selected[start] ?: contextualForm(window, word, start) ?: processWord(word)
        }
    }

    private fun predict(window: String, pending: Map<Int, String>, isCancelled: () -> Boolean): Map<Int, String> {
        val predictor = silero ?: return emptyMap()
        return try {
            predictor.predict(window, pending, isCancelled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            silero = null
            runCatching { predictor.close() }
            Logger.getLogger("BookMT").warning("Using RUAccent after Silero failure: ${failure.javaClass.simpleName}")
            emptyMap()
        }
    }

    private fun unambiguousForm(text: String, word: String, start: Int): String? = when {
        word.equals("берегу", true) && ON_THIS_BANK.containsMatchIn(text.take(start).replace("+", "")) -> word
        word.equals("уже", true) && TIME_CONTEXT.containsMatchIn(text.substring(start + word.length)) ->
            applyAccentPositions(word, intArrayOf(2))
        word.equals("все", true) && PLURAL_SUBJECT.containsMatchIn(text.substring(start + word.length)) &&
            SUBJECT_START.containsMatchIn(text.take(start).replace("+", "")) -> applyAccentPositions(word, intArrayOf(2))
        word.equals("плачу", true) && BEHIND.containsMatchIn(text.substring(start + word.length)) ->
            applyAccentPositions(word, intArrayOf(2))
        word.equals("воды", true) && WATER_REQUEST.containsMatchIn(text.substring(0, start).replace("+", "")) ->
            applyAccentPositions(word, intArrayOf(3))
        else -> null
    }

    private fun contextualForm(text: String, word: String, start: Int): String? {
        val end = start + word.length
        val key = word.lowercase()
        if (key !in CONTEXT_WORDS) return null
        val left = text.substring(maxOf(0, start - 40), start)
            .trimEnd().takeLastWhile { it.isLetter() || it == '+' }.replace("+", "").lowercase()
        val right = text.substring(end, minOf(text.length, end + 40))
            .trimStart().takeWhile { it.isLetter() || it == '+' }.replace("+", "").lowercase()
        val form = when (key) {
            "замок" -> if (left in setOf("дверной", "навесной", "кодовый", "врезной", "амбарный", "почтовый")) "зам+ок" else null
            "плачу" -> if (right == "за" && PAYMENT.containsMatchIn(text.substring(end))) "плач+у" else null
            "мука" -> if (left in setOf("пшеничная", "ржаная", "рисовая", "кукурузная", "овсяная")) "мук+а" else null
            "дома" -> if (left in setOf("я", "остался", "осталась", "сидел", "сидела", "буду") ||
                (left == "уже" && right.isEmpty())) "д+ома" else null
            "дорога" -> if (left in setOf("мне", "тебе", "нам", "вам") && right.isEmpty()) "дорог+а" else null
            "воды" -> if (left in setOf("стакан", "капля", "каплю", "глоток", "литр", "бутылка", "ведро", "немного")) "вод+ы" else null
            "окна" -> if (left in setOf("из", "у", "около", "возле", "мимо", "от")) "окн+а" else null
            "стоит" -> if (right in setOf("у", "около", "возле", "перед", "рядом", "неподвижно")) "сто+ит" else null
            "атлас" -> if (left in setOf("шёлковый", "шелковый", "гладкий", "блестящий")) "атл+ас" else null
            "все" -> if (right in setOf("еще", "ещё") && left in setOf("она", "он", "оно", "я", "ты")) "вс+ё" else null
            "лесу" -> if (left == "в") "лес+у" else null
            "боли" -> if (left == "от") "б+оли" else null
            "времени" -> "вр+емени"
            "свекла" -> "св+ёкла"
            else -> null
        } ?: return null
        val plain = fixCapital(word, form.replace("+", ""))
        return applyAccentPositions(plain, intArrayOf(form.indexOf('+')))
    }

    internal fun processWord(word: String): String {
        if ('+' in word || !word.any(::isCyrillic)) return word

        val lower = word.lowercase()
        val yoNormalized = yoWords.get(lower)?.let { fixCapital(word, it) } ?: word
        val normalizedLower = yoNormalized.lowercase()

        val dictPositions = accents.get(normalizedLower)
        if (dictPositions != null) {
            return applyAccentPositions(yoNormalized, dictPositions)
        }

        // Unknown word: if it contains 'ё'/'Ё', that vowel is unconditionally stressed in Russian.
        val yoIndex = normalizedLower.indexOf('ё')
        if (yoIndex >= 0) {
            return applyAccentPositions(yoNormalized, intArrayOf(yoIndex))
        }

        // The bundled classifier has 60 positions, including BOS and EOS.
        if (normalizedLower.length <= MAX_WORD_LENGTH && countRussianVowels(normalizedLower) > 1 && charAccentModel != null) {
            return try {
                charAccentModel.putAccent(yoNormalized)
            } catch (_: OrtException) {
                // A failed optional accent prediction should not stop the rest of the book.
                yoNormalized
            }
        }

        return yoNormalized
    }

    override fun close() {
        runCatching { silero?.close() }
        silero = null
        runCatching { charAccentModel?.close() }
        closeables.forEach { runCatching { it.close() } }
    }

    companion object {
        private val ALLOWED_CHARS = Regex("""[^a-zA-Z0-9\sа-яА-ЯёЁ—.,!?:;'(){}\[\]«»„“”\-+]""")
        private val CONTEXT_WORDS = setOf("замок", "плачу", "мука", "дома", "дорога", "воды", "окна",
            "стоит", "атлас", "все", "лесу", "боли", "времени", "свекла")
        private val PAYMENT = Regex("""^\s+за\s+(билет|проезд|покупк|ужин|обед|счёт|счет|квартир|аренд|товар|услуг|заказ)""",
            RegexOption.IGNORE_CASE)
        private val BEHIND = Regex("""^\s+за\s+(?:[а-яё]+(?:ой|ей|ым|им)\s+)?(?:дверью|стеной|ширмой|занавеской|углом|окном)(?!\p{L})""",
            RegexOption.IGNORE_CASE)
        private val ON_THIS_BANK = Regex("""(?<!\p{L})на\s+этом\s+$""", RegexOption.IGNORE_CASE)
        private val TIME_CONTEXT = Regex("""^\s+(?:позади|поздно|в\s+прошлом)(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val SUBJECT_START = Regex("""(?:^|[^\p{L}\d\s])\s*(?:(?:а|но|зато)\s+)?$""", RegexOption.IGNORE_CASE)
        private val WATER_REQUEST = Regex(
            """(?<![\p{L}-])(?:(?:дай|подай|налей|принеси|выпей)(?:те)?(?:-ка)?|хочу|хочешь|хотите|выпил[аи]?|попил[аи]?)""" +
                """(?:\s+(?:мне|ему|ей|нам|им|себе))?\s+$""", RegexOption.IGNORE_CASE,
        )
        private val PLURAL_SUBJECT = Regex("""^\s+(?:(?:ещ[её]|уже|вокруг|тут|там|здесь|давно|крепко|вместе)\s+){1,3}(?:не\s+)?[а-яё]+(?:али|яли|ели|или|ули|шли)(?:сь)?(?!\p{L})""",
            RegexOption.IGNORE_CASE)
        private const val MAX_WORD_LENGTH = 58
        private val WORD_PATTERN = Regex("""\+?[A-Za-zА-Яа-яЁё]+(?:\+[A-Za-zА-Яа-яЁё]+)*""")
        private const val RUSSIAN_VOWELS = "аеёиоуыэюя"

        fun loadFromAssets(
            context: Context,
            assetRoot: String,
            env: OrtEnvironment,
            extractedAccentModel: File,
        ): RuAccent {
            val closeables = mutableListOf<Closeable>()
            try {
                val (accentsBuf, accentsAfd) = mapAsset(context, "$assetRoot/ruaccent/dictionary/accents.bin")
                closeables += accentsAfd
                val (yoBuf, yoAfd) = mapAsset(context, "$assetRoot/ruaccent/dictionary/yo_words.bin")
                closeables += yoAfd

                val vocabLines = context.assets.open("$assetRoot/ruaccent/nn/nn_accent/vocab.txt")
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readLines() }

                val charModel = OnnxCharAccentModel(
                    env = env,
                    modelPath = extractedAccentModel.absolutePath,
                    vocabLines = vocabLines,
                )

                return RuAccent(
                    accents = BinaryAccentTable(accentsBuf),
                    yoWords = BinaryStringMap(yoBuf),
                    charAccentModel = charModel,
                    closeables = closeables,
                    silero = SileroStress(context, "$assetRoot/silero", env),
                )
            } catch (e: Throwable) {
                closeables.forEach { runCatching { it.close() } }
                throw e
            }
        }

        private fun mapAsset(context: Context, assetPath: String): Pair<ByteBuffer, AssetFileDescriptor> {
            val afd = context.assets.openFd(assetPath)
            val channel = afd.createInputStream().channel
            val buffer = channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.length)
            buffer.order(ByteOrder.LITTLE_ENDIAN)
            return buffer to afd
        }

        internal fun isCyrillic(c: Char): Boolean =
            c in 'а'..'я' || c in 'А'..'Я' || c == 'ё' || c == 'Ё'

        internal fun countRussianVowels(lowerWord: String): Int =
            lowerWord.count { it in RUSSIAN_VOWELS }

        internal fun fixCapital(source: String, target: String): String {
            if (source.length != target.length) return target
            val sb = StringBuilder(target.length)
            for (i in source.indices) {
                sb.append(if (source[i].isUpperCase()) target[i].uppercaseChar() else target[i].lowercaseChar())
            }
            return sb.toString()
        }

        internal fun applyAccentPositions(word: String, positions: IntArray): String {
            if (positions.isEmpty()) return word
            val sb = StringBuilder(word.length + positions.size)
            var posIdx = 0
            for (i in word.indices) {
                while (posIdx < positions.size && positions[posIdx] == i) {
                    sb.append('+')
                    posIdx++
                }
                sb.append(word[i])
            }
            while (posIdx < positions.size && positions[posIdx] == word.length) {
                sb.append('+')
                posIdx++
            }
            return sb.toString()
        }
    }
}

/** Interface for character-level neural accent prediction, allowing pure-JVM unit tests. */
internal interface CharAccentPredictor : Closeable {
    fun putAccent(word: String): String
}

/**
 * ONNX Runtime wrapper for RUAccent's `nn_accent/model.onnx` (RoFormer char classifier, 0.8 MB).
 * Labels: 0 = NO, 1 = STRESS_PRIMARY, 2 = STRESS_SECONDARY.
 */
internal class OnnxCharAccentModel(
    private val env: OrtEnvironment,
    modelPath: String,
    vocabLines: List<String>,
) : CharAccentPredictor {

    private val session: OrtSession
    private val inputNames: Set<String>
    private val vocab: Map<String, Long>
    private val unknownId: Long
    private val bosId: Long
    private val eosId: Long

    init {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(2)
            setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        }
        session = env.createSession(modelPath, opts)
        opts.close()
        inputNames = session.inputNames

        val map = HashMap<String, Long>(vocabLines.size * 2)
        vocabLines.forEachIndexed { index, raw ->
            val token = raw.trimEnd('\r', '\n')
            if (token.isNotEmpty()) map[token] = index.toLong()
        }
        vocab = map
        unknownId = vocab["[unk]"] ?: 1L
        bosId = vocab["[bos]"] ?: 2L
        eosId = vocab["[eos]"] ?: 3L
    }

    override fun putAccent(word: String): String {
        val lower = word.lowercase()
        val seqLen = lower.length + 2
        val ids = LongArray(seqLen)
        ids[0] = bosId
        for (i in lower.indices) {
            ids[i + 1] = vocab[lower[i].toString()] ?: unknownId
        }
        ids[seqLen - 1] = eosId

        val shape = longArrayOf(1L, seqLen.toLong())
        val tensors = LinkedHashMap<String, OnnxTensor>(3)
        try {
            if ("input_ids" in inputNames) {
                tensors["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape)
            }
            if ("attention_mask" in inputNames) {
                val mask = LongArray(seqLen) { 1L }
                tensors["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(mask), shape)
            }
            if ("token_type_ids" in inputNames) {
                val types = LongArray(seqLen)
                tensors["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(types), shape)
            }

            session.run(tensors).use { result ->
                @Suppress("UNCHECKED_CAST")
                val logits = (result[0].value as Array<Array<FloatArray>>)[0]
                var bestPosition = -1
                var confidence = STRESS_THRESHOLD
                for (charIdx in word.indices) {
                    if (lower[charIdx] !in "аеёиоуыэюя") continue
                    val pos = charIdx + 1
                    if (pos < logits.size) {
                        val row = logits[pos]
                        val (bestLabel, bestProb) = argmaxSoftmax(row)
                        if (bestLabel == LABEL_STRESS_PRIMARY && bestProb >= confidence) {
                            bestPosition = charIdx
                            confidence = bestProb
                        }
                    }
                }
                return if (bestPosition < 0) word else RuAccent.applyAccentPositions(word, intArrayOf(bestPosition))
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    override fun close() {
        runCatching { session.close() }
    }

    companion object {
        private const val LABEL_STRESS_PRIMARY = 1
        private const val STRESS_THRESHOLD = 0.55f

        internal fun argmaxSoftmax(logits: FloatArray): Pair<Int, Float> {
            var maxVal = Float.NEGATIVE_INFINITY
            var maxIdx = 0
            for (i in logits.indices) {
                if (logits[i] > maxVal) {
                    maxVal = logits[i]
                    maxIdx = i
                }
            }
            var sum = 0.0
            for (v in logits) {
                sum += exp((v - maxVal).toDouble())
            }
            val prob = if (sum > 0.0) (1.0 / sum).toFloat() else 0f
            return maxIdx to prob
        }
    }
}

/**
 * Zero-allocation reader for the `BMTA` sorted binary accent table generated by `tools/prepare_tts.py`.
 * Layout: `"BMTA"` (4B) | `count` (LE uint32) | `offsets[count]` (LE uint32) | records...
 * Record: `keyLen` (uint8) | `keyBytes` (UTF-8) | `numPos` (uint8) | `positions[numPos]` (uint8).
 */
internal class BinaryAccentTable(private val buffer: ByteBuffer) {
    private val count: Int

    init {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        require(
            buffer.limit() >= 8 &&
                buffer.get(0) == 'B'.code.toByte() &&
                buffer.get(1) == 'M'.code.toByte() &&
                buffer.get(2) == 'T'.code.toByte() &&
                buffer.get(3) == 'A'.code.toByte()
        ) { "Invalid BMTA accent table header" }
        count = buffer.getInt(4)
    }

    fun get(lowerKey: String): IntArray? {
        val needle = lowerKey.toByteArray(Charsets.UTF_8)
        if (needle.size > 255) return null
        val recOffset = binarySearchRecord(buffer, count, needle)
        if (recOffset < 0) return null
        val keyLen = buffer.get(recOffset).toInt() and 0xFF
        val numPosOffset = recOffset + 1 + keyLen
        val numPos = buffer.get(numPosOffset).toInt() and 0xFF
        return IntArray(numPos) { idx -> buffer.get(numPosOffset + 1 + idx).toInt() and 0xFF }
    }
}

/**
 * Zero-allocation reader for the `BMTM` sorted binary string->string map (`yo_words.bin`).
 * Layout: `"BMTM"` (4B) | `count` (LE uint32) | `offsets[count]` (LE uint32) | records...
 * Record: `keyLen` (uint8) | `keyBytes` (UTF-8) | `valLen` (uint8) | `valBytes` (UTF-8).
 */
internal class BinaryStringMap(private val buffer: ByteBuffer) {
    private val count: Int

    init {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        require(
            buffer.limit() >= 8 &&
                buffer.get(0) == 'B'.code.toByte() &&
                buffer.get(1) == 'M'.code.toByte() &&
                buffer.get(2) == 'T'.code.toByte() &&
                buffer.get(3) == 'M'.code.toByte()
        ) { "Invalid BMTM string map header" }
        count = buffer.getInt(4)
    }

    fun get(lowerKey: String): String? {
        val needle = lowerKey.toByteArray(Charsets.UTF_8)
        if (needle.size > 255) return null
        val recOffset = binarySearchRecord(buffer, count, needle)
        if (recOffset < 0) return null
        val keyLen = buffer.get(recOffset).toInt() and 0xFF
        val valLenOffset = recOffset + 1 + keyLen
        val valLen = buffer.get(valLenOffset).toInt() and 0xFF
        val valBytes = ByteArray(valLen)
        val valStart = valLenOffset + 1
        for (i in 0 until valLen) {
            valBytes[i] = buffer.get(valStart + i)
        }
        return String(valBytes, Charsets.UTF_8)
    }
}

private fun binarySearchRecord(buffer: ByteBuffer, count: Int, needle: ByteArray): Int {
    var lo = 0
    var hi = count - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val recOffset = buffer.getInt(8 + mid * 4)
        val keyLen = buffer.get(recOffset).toInt() and 0xFF
        val cmp = compareUnsignedBytes(buffer, recOffset + 1, keyLen, needle)
        when {
            cmp < 0 -> lo = mid + 1
            cmp > 0 -> hi = mid - 1
            else -> return recOffset
        }
    }
    return -1
}

private fun compareUnsignedBytes(buffer: ByteBuffer, offset: Int, len: Int, needle: ByteArray): Int {
    val minLen = minOf(len, needle.size)
    for (i in 0 until minLen) {
        val a = buffer.get(offset + i).toInt() and 0xFF
        val b = needle[i].toInt() and 0xFF
        if (a != b) return a - b
    }
    return len - needle.size
}
