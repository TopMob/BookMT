package com.TopMob.bookmt.data.tts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.TopMob.bookmt.domain.model.VoiceProfile
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Bundled offline TeraTTSv2 backend running directly on ONNX Runtime (`onnxruntime-android`)
 * with bundled RUAccent dictionaries + neural character fallback.
 *
 * Output: 44,100 Hz mono float32 PCM. Sessions are shared across all voices because speaker
 * identity is controlled solely by lightweight style tensors (`style_ttl`, `style_dp`).
 */
class BundledTeraTtsBackend(
    private val assetDir: String = DefaultVoices.BUNDLED_ASSET_DIR,
    private val numThreads: Int = 4,
) : TtsModelBackend {

    override val descriptor = TtsModelDescriptor(
        id = DefaultVoices.BUNDLED_MODEL_ID,
        displayName = "TeraTTSv2 (RU/EN)",
        kind = TtsModelKind.TERATTS,
        isBundled = true,
        licenseAssetPath = "licenses/TTS-NOTICE.txt",
        voices = DefaultVoices.allBundled,
    )

    override fun createSession(context: Context): TtsSynthesisSession {
        val modelDir = ensureOnnxModelsExtracted(context, assetDir)
        val env = OrtEnvironment.getEnvironment()
        val indexer = TeraUnicodeIndexer.fromStream(context.assets.open("$assetDir/unicode_indexer.bin"))
        val accentizer = RuAccent.loadFromAssets(
            context = context,
            assetRoot = assetDir,
            env = env,
            extractedAccentModel = File(modelDir, "nn_accent.onnx"),
        )
        return TeraTtsSession(
            context = context,
            assetDir = assetDir,
            modelDir = modelDir,
            env = env,
            indexer = indexer,
            accentizer = accentizer,
            numThreads = numThreads,
        )
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        internal const val SAMPLES_PER_FRAME = 3_072
        internal const val BASE_SPEED = 1.05f
        internal const val GUIDANCE = 3.0f
        internal const val SEED = 1234L
        private const val CACHE_DIR_NAME = "tts_teratts_models"
        private const val MODEL_MARKER_VERSION = "teratts-v2-1"

        private val ONNX_ASSET_MAP = listOf(
            "models/duration_predictor.onnx" to "duration_predictor.onnx",
            "models/text_encoder.onnx" to "text_encoder.onnx",
            "models/sampler_distilled_cfg3_8step.onnx" to "sampler_distilled_cfg3_8step.onnx",
            "models/vocoder.onnx" to "vocoder.onnx",
            "ruaccent/nn/nn_accent/model.onnx" to "nn_accent.onnx",
        )

        private val extractLock = Any()

        internal fun ensureOnnxModelsExtracted(context: Context, assetDir: String): File =
            synchronized(extractLock) {
                val version = MODEL_MARKER_VERSION
                val destDir = File(context.filesDir, CACHE_DIR_NAME)
                val marker = File(destDir, ".ready")
                if (marker.isFile && runCatching { marker.readText().trim() }.getOrNull() == version &&
                    ONNX_ASSET_MAP.all { File(destDir, it.second).isFile }
                ) {
                    return@synchronized destDir
                }
                destDir.mkdirs()
                marker.delete()
                for ((relAsset, fileName) in ONNX_ASSET_MAP) {
                    val target = File(destDir, fileName)
                    val part = File(destDir, "$fileName.part")
                    context.assets.open("$assetDir/$relAsset").use { input ->
                        FileOutputStream(part).use { out -> input.copyTo(out, 256 * 1024) }
                    }
                    if (target.exists()) target.delete()
                    check(part.renameTo(target)) { "Failed to stage $fileName" }
                }
                marker.writeText(version)
                destDir
            }
    }
}
