package com.TopMob.bookmt.data.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.res.AssetFileDescriptor
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.nio.channels.FileChannel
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
) : Closeable {

    fun processAll(text: String): String {
        val cleaned = ALLOWED_CHARS.replace(text, "")
        return WORD_PATTERN.replace(cleaned) { match ->
            processWord(match.value)
        }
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

        if (countRussianVowels(normalizedLower) > 1 && charAccentModel != null) {
            return charAccentModel.putAccent(yoNormalized)
        }

        return yoNormalized
    }

    override fun close() {
        runCatching { charAccentModel?.close() }
        closeables.forEach { runCatching { it.close() } }
    }

    companion object {
        private val ALLOWED_CHARS = Regex("""[^a-zA-Z0-9\sа-яА-ЯёЁ—.,!?:;'(){}\[\]«»„“”\-+]""")
        private val WORD_PATTERN = Regex("""[A-Za-zА-Яа-яЁё]+(?:\+[A-Za-zА-Яа-яЁё]+)*""")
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
                val sb = StringBuilder(word.length + 2)
                for (charIdx in word.indices) {
                    val pos = charIdx + 1
                    if (pos < logits.size) {
                        val row = logits[pos]
                        val (bestLabel, bestProb) = argmaxSoftmax(row)
                        if (bestLabel == LABEL_STRESS_PRIMARY && bestProb >= STRESS_THRESHOLD) {
                            sb.append('+')
                        }
                    }
                    sb.append(word[charIdx])
                }
                return sb.toString()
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
