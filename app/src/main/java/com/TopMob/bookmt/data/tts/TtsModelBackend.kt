package com.TopMob.bookmt.data.tts

import android.content.Context
import com.TopMob.bookmt.domain.model.SpeakerRole
import com.TopMob.bookmt.domain.model.VoiceProfile
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig

/** Raw synthesized PCM audio produced by a [TtsSynthesisSession]. */
data class SynthesizedAudio(
    val samples: FloatArray,
    val sampleRate: Int,
)

/** Metadata describing a pluggable offline TTS model backend. */
data class TtsModelDescriptor(
    val id: String,
    val displayName: String,
    val licenseAssetPath: String?,
    val voices: List<VoiceProfile>,
)

/** Active native synthesis session for a single [TtsModelBackend]. */
interface TtsSynthesisSession {
    fun synthesize(
        text: String,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio

    fun release()
}

/**
 * Abstraction over a concrete offline TTS model (e.g. Supertonic-3, Piper/VITS, Kokoro).
 * Swapping or importing a new model only requires providing another [TtsModelBackend]
 * without modifying [OnnxTtsEngine] playback, audio focus, or dialogue logic.
 */
interface TtsModelBackend {
    val descriptor: TtsModelDescriptor
    fun createSession(context: Context): TtsSynthesisSession
}

/** Bundled Supertonic-3 int8 multi-speaker backend (F1..F5 = 0..4, M1..M5 = 5..9). */
class SupertonicTtsBackend(
    private val assetDir: String = DEFAULT_ASSET_DIR,
    private val numThreads: Int = 2,
    private val numSteps: Int = 8,
) : TtsModelBackend {

    override val descriptor = TtsModelDescriptor(
        id = "supertonic-3",
        displayName = "Supertonic-3",
        licenseAssetPath = "licenses/Supertonic-3.txt",
        voices = listOf(
            DefaultVoices.female,
            DefaultVoices.male,
            DefaultVoices.femaleDialogue,
            DefaultVoices.maleDialogue,
        ),
    )

    override fun createSession(context: Context): TtsSynthesisSession {
        val tts = createRuntime(context, assetDir, numThreads)
        return object : TtsSynthesisSession {
            override fun synthesize(
                text: String,
                voice: VoiceProfile,
                language: String,
                isCancelled: () -> Boolean,
            ): SynthesizedAudio {
                val audio = tts.generateWithConfigAndCallback(
                    text,
                    GenerationConfig(
                        sid = voice.speakerId,
                        speed = voice.speed,
                        numSteps = numSteps,
                        extra = mapOf("lang" to language),
                    ),
                ) { if (isCancelled()) 0 else 1 }
                return SynthesizedAudio(audio.samples, audio.sampleRate)
            }

            override fun release() = tts.release()
        }
    }

    companion object {
        const val DEFAULT_ASSET_DIR = "tts/supertonic-3"

        fun createRuntime(
            context: Context,
            assetDir: String = DEFAULT_ASSET_DIR,
            numThreads: Int = 2,
        ): OfflineTts = OfflineTts(
            context.assets,
            OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    supertonic = OfflineTtsSupertonicModelConfig(
                        durationPredictor = "$assetDir/duration_predictor.int8.onnx",
                        textEncoder = "$assetDir/text_encoder.int8.onnx",
                        vectorEstimator = "$assetDir/vector_estimator.int8.onnx",
                        vocoder = "$assetDir/vocoder.int8.onnx",
                        ttsJson = "$assetDir/tts.json",
                        unicodeIndexer = "$assetDir/unicode_indexer.bin",
                        voiceStyle = "$assetDir/voice.bin",
                    ),
                    numThreads = numThreads,
                    provider = "cpu",
                ),
            ),
        )
    }
}

/**
 * Ready-to-use sherpa-onnx VITS/Piper backend supporting either bundled assets
 * (`useAssets = true`) or user-imported local filesystem paths (`useAssets = false`).
 */
class VitsPiperTtsBackend(
    override val descriptor: TtsModelDescriptor,
    private val modelPath: String,
    private val tokensPath: String,
    private val dataDir: String = "",
    private val lexiconPath: String = "",
    private val useAssets: Boolean = false,
    private val numThreads: Int = 2,
) : TtsModelBackend {

    override fun createSession(context: Context): TtsSynthesisSession {
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = modelPath,
                    lexicon = lexiconPath,
                    tokens = tokensPath,
                    dataDir = dataDir,
                ),
                numThreads = numThreads,
                provider = "cpu",
            ),
        )
        val tts = if (useAssets) OfflineTts(context.assets, config) else OfflineTts(null, config)
        return object : TtsSynthesisSession {
            override fun synthesize(
                text: String,
                voice: VoiceProfile,
                language: String,
                isCancelled: () -> Boolean,
            ): SynthesizedAudio {
                val audio = tts.generateWithCallback(
                    text = text,
                    sid = voice.speakerId,
                    speed = voice.speed,
                ) { if (isCancelled()) 0 else 1 }
                return SynthesizedAudio(audio.samples, audio.sampleRate)
            }

            override fun release() = tts.release()
        }
    }
}
