package com.TopMob.bookmt.data.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.Closeable
import java.nio.LongBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException

internal fun interface SileroPredictor : Closeable {
    fun predict(window: String, targets: Map<Int, String>, isCancelled: () -> Boolean): Map<Int, String>
    override fun close() = Unit
}

internal class SileroStress(
    private val context: Context,
    private val root: String,
    private val env: OrtEnvironment,
) : SileroPredictor {
    private val forms by lazy { BinaryStringMap(map("forms.bin")) }
    private val exceptions by lazy { BinaryStringMap(map("exceptions.bin")) }
    private val grams by lazy { BinaryStringMap(map("ngrams.bin")) }
    private val tokens by lazy { BinaryStringMap(map("tokens.bin")) }
    private val phrases by lazy { map("phrases.bin") }
    private val entries = LinkedHashMap<String, Homograph>(32, 0.75f, true)
    private val solver = SileroContext { tokens.get(it)?.toLong() }
    private val contextModel = lazy { open("context.onnx") }
    private val wordModel = lazy { open("word.onnx") }

    override fun predict(
        window: String,
        targets: Map<Int, String>,
        isCancelled: () -> Boolean,
    ): Map<Int, String> {
        val result = mutableMapOf<Int, String>()
        val pending = mutableListOf<Pair<Int, String>>()
        for ((start, source) in targets) {
            if (isCancelled()) throw CancellationException("Read aloud stopped")
            val word = source.lowercase()
            if (RuAccent.countRussianVowels(word) == 0) continue
            if ((word == "то" || word == "ка" || word == "таки") && window.getOrNull(start - 1) == '-') {
                result[start] = source
                continue
            }
            val form = if ('ё' in word) word.replace("ё", "+ё") else {
                homograph(word)?.let { entry ->
                    solver.resolve(window, start, word, entry) { ids ->
                        infer(contextModel.value, ids, 1) { it[0][0][0] }
                    }
                } ?: exceptions.get(word)
            }
            if (form == null) pending += start to source
            else result[start] = restoreCase(source, form)
        }
        for (batch in pending.chunked(32)) {
            if (isCancelled()) throw CancellationException("Read aloud stopped")
            val rows = batch.map { ngrams(it.second.lowercase()) }
            val width = rows.maxOf { it.size }
            val ids = LongArray(rows.size * width)
            rows.forEachIndexed { index, row -> row.copyInto(ids, index * width) }
            infer(wordModel.value, ids, rows.size) { outputs ->
                batch.forEachIndexed { i, (start, source) ->
                    val form = wordForm(source.lowercase(), outputs[0][i], outputs[1][i])
                    if (form != null) result[start] = restoreCase(source, form)
                }
            }
        }
        return result
    }

    private fun homograph(word: String): Homograph? {
        entries[word]?.let { return it }
        val (variants, start, length) = forms.get(word)?.split('\t') ?: return null
        val bytes = ByteArray(length.toInt())
        if (bytes.isNotEmpty()) phrases.duplicate().apply { position(start.toInt()) }.get(bytes)
        val rules = bytes.toString(Charsets.UTF_8).lineSequence().filter { it.isNotEmpty() }
            .map { it.substringBefore('\t') to it.substringAfter('\t') }.toList()
        val entry = Homograph(variants.ifEmpty { null }, rules)
        if (entries.size >= 32) entries.remove(entries.keys.first())
        entries[word] = entry
        return entry
    }

    private fun ngrams(word: String): LongArray {
        val text = "<$word>"
        val ids = LongArray(text.length * 4)
        var size = 0
        for (length in 1..4) {
            for (i in 0..text.length - length) {
                val id = grams.get(text.substring(i, i + length)) ?: continue
                ids[size++] = id.toLong()
            }
        }
        return if (size == 0) longArrayOf(requireNotNull(grams.get("UNK")).toLong()) else ids.copyOf(size)
    }

    private fun map(name: String) = context.assets.openFd("$root/$name").use { asset ->
        asset.createInputStream().use { stream ->
            stream.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
        }
    }

    private fun open(name: String) = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        env.createSession(map(name), options)
    }

    private fun <T> infer(session: OrtSession, ids: LongArray, rows: Int, read: (List<Array<FloatArray>>) -> T): T {
        val shape = longArrayOf(rows.toLong(), (ids.size / rows).toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { input ->
            session.run(mapOf("ids" to input)).use { output ->
                @Suppress("UNCHECKED_CAST")
                return read(List(output.size()) { output[it].value as Array<FloatArray> })
            }
        }
    }

    override fun close() {
        for (model in listOf(contextModel, wordModel)) {
            if (model.isInitialized()) runCatching { model.value.close() }
        }
    }

    companion object {
        internal fun restoreCase(source: String, form: String): String {
            val plain = form.replace("+", "")
            require(plain.replace('ё', 'е') == source.lowercase().replace('ё', 'е'))
            return RuAccent.applyAccentPositions(RuAccent.fixCapital(source, plain), intArrayOf(form.indexOf('+')))
        }

        internal fun wordForm(word: String, stress: FloatArray, yo: FloatArray): String? {
            val vowels = word.indices.filter { word[it] in "аеёиоуыэюя" }
            val syllable = if (vowels.size == 1) 0 else stress.indexOfFirst { it > 0.5f }
            val position = vowels.getOrNull(syllable) ?: return null
            val changeYo = word[position] == 'е' &&
                yo.indexOfFirst { it > 0.5f } == word.take(position + 1).count { it == 'е' }
            val vowel = if (changeYo) 'ё' else word[position]
            return word.replaceRange(position, position + 1, "+$vowel")
        }
    }
}
