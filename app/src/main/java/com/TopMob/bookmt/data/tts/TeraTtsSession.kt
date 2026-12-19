package com.TopMob.bookmt.data.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.model.VoiceProfile
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

private data class VoiceStyle(val ttl: FloatArray, val dp: FloatArray, val sampler: FloatArray?)

internal class TeraTtsSession(
    private val context: Context,
    private val assetDir: String,
    modelDir: File,
    private val env: OrtEnvironment,
    private val indexer: TeraUnicodeIndexer,
    private val accentizer: RussianPronunciation,
    numThreads: Int,
) : TeraNarrationSession {

    private val textEncoder: OrtSession
    private val durationPredictor: OrtSession
    private val sampler: OrtSession
    private val vocoder: OrtSession
    private val styles = ConcurrentHashMap<String, VoiceStyle>()
    @Volatile private var released = false

    init {
        fun open(name: String): OrtSession {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(numThreads)
                setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            }
            return try {
                env.createSession(File(modelDir, name).absolutePath, opts)
            } finally {
                opts.close()
            }
        }
        val opened = mutableListOf<OrtSession>()
        try {
            textEncoder = open("text_encoder.onnx").also { opened += it }
            durationPredictor = open("duration_predictor.onnx").also { opened += it }
            sampler = open("sampler_distilled_cfg3_8step.onnx").also { opened += it }
            vocoder = open("vocoder.onnx")
        } catch (failure: Throwable) {
            opened.forEach { runCatching { it.close() } }
            accentizer.close()
            throw failure
        }
    }

    override val pronunciationRevision: Long get() = accentizer.revision

    override fun prepareClauses(
        segment: TextSegment,
        normalized: SpeechTextNormalizer.NormalizedSpeech,
        bookId: Long?,
        isCancelled: () -> Boolean,
    ) = TeraTtsTextPrep.prepareClauses(segment, normalized, bookId, indexer, accentizer, isCancelled)

    override fun synthesizePrepared(
        clause: SpeechClause,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio = generate(voice, isCancelled) {
        TeraTtsTextPrep.encode(clause.text, language, indexer)
    }

    override fun predictedSeconds(text: String, voice: VoiceProfile): Float {
        val prepared = TeraTtsTextPrep.encode(text, "ru", indexer) ?: return 0f
        return predictDuration(prepared.durationIds, voiceStyle(voice, NarrationProfile.forVoice(voice)))
    }

    private fun voiceStyle(voice: VoiceProfile, profile: NarrationProfile?): VoiceStyle {
        val name = voice.modelAssetPath.ifBlank { "ru_f1" }
        val folder = profile?.style?.let { "$name/$it" } ?: name
        return styles.getOrPut(folder) { loadStyle(folder, profile?.style != null) }
    }

    private fun predictDuration(ids: LongArray, style: VoiceStyle): Float {
        val length = ids.size.toLong()
        OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, length)).use { tokens ->
            val ones = FloatBuffer.wrap(FloatArray(ids.size) { 1f })
            OnnxTensor.createTensor(env, ones, longArrayOf(1L, 1L, length)).use { mask ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(style.dp), longArrayOf(1L, 8L, 16L)).use { dp ->
                    val inputs = mapOf("text_ids" to tokens, "style_dp" to dp, "text_mask" to mask)
                    return durationPredictor.run(inputs).use { (it[0] as OnnxTensor).floatBuffer.get(0) }
                }
            }
        }
    }

    override fun synthesize(
        text: String,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio = generate(voice, isCancelled) {
        TeraTtsTextPrep.prepare(text, language, indexer, accentizer, isCancelled)
    }

    private fun generate(
        voice: VoiceProfile,
        isCancelled: () -> Boolean,
        prepare: () -> PreparedTeraText?,
    ): SynthesizedAudio {
        if (released || isCancelled()) return SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)
        val prepared = prepare()
            ?: return SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)

        val text = prepared.russianText
        val profile = if (text != null) NarrationProfile.forVoice(voice) else null
        val style = voiceStyle(voice, profile)
        val speed = voice.speed.coerceIn(0.5f, SpeechAudio.MAX_SYNTHESIS_SPEED)
        val durationScale = if (text != null && profile != null) profile.synthesisScale(text, speed) else 1f / speed
        val rawDuration = predictDuration(prepared.durationIds, style)

        val tLen = prepared.modelIds.size.toLong()

        val textIdsTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(prepared.modelIds), longArrayOf(1L, tLen))
        val textMaskTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(prepared.modelIds.size) { 1f }), longArrayOf(1L, 1L, tLen))
        val styleTtlTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(style.ttl), longArrayOf(1L, 50L, 256L))
        val guidanceTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(BundledTeraTtsBackend.GUIDANCE)), longArrayOf(1L))

        try {
            if (released || isCancelled()) return SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)
            val durationSec = rawDuration * durationScale / BundledTeraTtsBackend.BASE_SPEED
            if (!durationSec.isFinite() || durationSec <= 0f) {
                return SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)
            }
            val latentLen = maxOf(1, ceil(durationSec * BundledTeraTtsBackend.SAMPLE_RATE / BundledTeraTtsBackend.SAMPLES_PER_FRAME).toInt())
            val maxSamples = (durationSec * BundledTeraTtsBackend.SAMPLE_RATE).roundToInt().coerceAtLeast(1)

            if (released || isCancelled()) return SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)
            return textEncoder.run(
                mapOf("text_ids" to textIdsTensor, "style_ttl" to styleTtlTensor, "text_mask" to textMaskTensor)
            ).use { encRes ->
                if (released || isCancelled()) return@use SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)
                val textEmb = encRes[0] as OnnxTensor
                val initLatent = OnnxTensor.createTensor(env, FloatBuffer.wrap(gaussianNoise(144 * latentLen)), longArrayOf(1L, 144L, latentLen.toLong()))
                val latentMask = OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(latentLen) { 1f }), longArrayOf(1L, 1L, latentLen.toLong()))
                var samplerStyle: OnnxTensor? = null
                try {
                    samplerStyle = style.sampler?.let {
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(it), longArrayOf(1L, 50L, 256L))
                    }
                    sampler.run(
                        mapOf(
                            "initial_latent" to initLatent,
                            "text_emb" to textEmb,
                            "style_ttl" to (samplerStyle ?: styleTtlTensor),
                            "latent_mask" to latentMask,
                            "text_mask" to textMaskTensor,
                            "guidance" to guidanceTensor,
                        )
                    ).use { sampRes ->
                        if (released || isCancelled()) return@use SynthesizedAudio(FloatArray(0), BundledTeraTtsBackend.SAMPLE_RATE)
                        val latent = sampRes[0] as OnnxTensor
                        vocoder.run(mapOf("latent" to latent)).use { vocRes ->
                            val fb = (vocRes[0] as OnnxTensor).floatBuffer
                            val count = minOf(maxSamples, fb.remaining())
                            val samples = FloatArray(count)
                            fb.get(samples, 0, count)
                            SynthesizedAudio(samples, BundledTeraTtsBackend.SAMPLE_RATE)
                        }
                    }
                } finally {
                    runCatching { samplerStyle?.close() }
                    runCatching { initLatent.close() }
                    runCatching { latentMask.close() }
                }
            }
        } finally {
            listOf(textIdsTensor, textMaskTensor, styleTtlTensor, guidanceTensor)
                .forEach { runCatching { it.close() } }
        }
    }

    private fun loadStyle(name: String, separateSampler: Boolean): VoiceStyle {
        fun readFloats(relPath: String, expectedCount: Int): FloatArray {
            val bytes = context.assets.open("$assetDir/styles/$name/$relPath").use { it.readBytes() }
            require(bytes.size == expectedCount * 4) { "Unexpected style size for $name/$relPath: ${bytes.size}" }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(expectedCount).also { buf.get(it) }
        }
        return VoiceStyle(
            ttl = readFloats("style_ttl.bin", 50 * 256),
            dp = readFloats("style_dp.bin", 8 * 16),
            sampler = if (separateSampler) readFloats("style_sampler.bin", 50 * 256) else null,
        )
    }

    override fun release() {
        if (released) return
        released = true
        listOf(textEncoder, durationPredictor, sampler, vocoder).forEach { runCatching { it.close() } }
        runCatching { accentizer.close() }
    }

    private fun gaussianNoise(size: Int): FloatArray {
        val rng = Random(BundledTeraTtsBackend.SEED)
        val out = FloatArray(size)
        var i = 0
        while (i < size) {
            val u1 = rng.nextDouble().coerceAtLeast(1e-12)
            val u2 = rng.nextDouble()
            val r = sqrt(-2.0 * ln(u1))
            val theta = 2.0 * PI * u2
            out[i++] = (r * cos(theta)).toFloat()
            if (i < size) out[i++] = (r * kotlin.math.sin(theta)).toFloat()
        }
        return out
    }
}
