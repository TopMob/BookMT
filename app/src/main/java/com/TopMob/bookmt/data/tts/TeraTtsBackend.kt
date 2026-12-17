package com.TopMob.bookmt.data.tts

import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import java.io.File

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
        val env = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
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
        internal const val BASE_SPEED = 1.0f
        internal const val GUIDANCE = 3.0f
        internal const val SEED = 1234L
        private const val CACHE_DIR_NAME = "tts_teratts_models"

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
                val version = context.assets.open("$assetDir/revision.txt").bufferedReader().use { it.readText().trim() }
                val lengths = ONNX_ASSET_MAP.associate { (asset, name) ->
                    name to context.assets.openFd("$assetDir/$asset").use { it.length }
                }
                val destDir = File(context.filesDir, CACHE_DIR_NAME)
                val paths = ONNX_ASSET_MAP.associate { (asset, name) -> name to "$assetDir/$asset" }
                installVoiceFiles(
                    destDir, version, lengths,
                    availableBytes = {
                        if (Build.VERSION.SDK_INT >= 26) {
                            val storage = context.getSystemService(StorageManager::class.java)
                            storage?.getAllocatableBytes(storage.getUuidForPath(destDir))
                        } else StatFs(destDir.path).availableBytes
                    },
                    reserve = { fd, size ->
                        if (Build.VERSION.SDK_INT >= 26) {
                            val storage = context.getSystemService(StorageManager::class.java)
                            if (storage != null && (Build.VERSION.SDK_INT < 27 || storage.isAllocationSupported(fd))) {
                                storage.allocateBytes(fd, size)
                            }
                        }
                    },
                    open = { name -> context.assets.open(paths.getValue(name)) },
                )
                destDir
            }
    }
}
