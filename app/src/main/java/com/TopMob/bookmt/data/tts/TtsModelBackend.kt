package com.TopMob.bookmt.data.tts

import android.content.Context
import com.TopMob.bookmt.domain.model.TextSegment
import com.TopMob.bookmt.domain.model.VoiceProfile
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig

/** Supported offline TTS architectures. */
enum class TtsModelKind {
    TERATTS,
    PIPER_PAIR,
    VITS_PIPER,
    KOKORO,
    SUPERTONIC,
}

/** Raw synthesized PCM audio produced by a [TtsSynthesisSession]. */
data class SynthesizedAudio(
    val samples: FloatArray,
    val sampleRate: Int,
)

/** Metadata describing a pluggable offline TTS model package (bundled or locally imported). */
data class TtsModelDescriptor(
    val id: String,
    val displayName: String,
    val kind: TtsModelKind,
    val isBundled: Boolean,
    val licenseAssetPath: String?,
    val voices: List<VoiceProfile>,
    val sizeBytes: Long = 0L,
)

/** Active native synthesis session for a single [TtsModelBackend]. */
interface TtsSynthesisSession {
    val pronunciationRevision: Long get() = 0L

    fun prepareClauses(
        segment: TextSegment,
        normalized: SpeechTextNormalizer.NormalizedSpeech,
        bookId: Long?,
        isCancelled: () -> Boolean = { false },
    ): List<SpeechClause> = splitIntoSpeechClauses(normalized.text, segment.pauseAfterMs)

    fun synthesizePrepared(
        clause: SpeechClause,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio = synthesize(clause.text, voice, language, isCancelled)

    fun synthesize(
        text: String,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio

    fun release()
}

/**
 * Abstraction over a concrete offline TTS model (TeraTTSv2, Piper/VITS, Kokoro, Supertonic).
 * Swapping or importing a new model only requires providing another [TtsModelBackend]
 * without modifying [OnnxTtsEngine] playback, audio focus, or dialogue logic.
 */
interface TtsModelBackend {
    val descriptor: TtsModelDescriptor
    fun createSession(context: Context): TtsSynthesisSession
}

/**
 * Keeps warm [OfflineTts] runtimes keyed by `(modelPath, tokensPath)` so switching between
 * paired single-speaker Piper models (e.g. female + male) has zero reload latency.
 */
private class MultiVoiceVitsSession(
    private val context: Context,
    private val espeakDataDir: String,
    private val lexiconPath: String,
    private val useAssets: Boolean,
    private val numThreads: Int,
) : TtsSynthesisSession {
    private val lock = Any()
    @Volatile
    private var released = false
    private val runtimes = LinkedHashMap<Pair<String, String>, OfflineTts>(4, 0.75f, true)

    override fun synthesize(
        text: String,
        voice: VoiceProfile,
        language: String,
        isCancelled: () -> Boolean,
    ): SynthesizedAudio {
        val tts = synchronized(lock) {
            check(!released) { "TTS session has already been released" }
            val key = voice.modelAssetPath to voice.tokensAssetPath
            runtimes.getOrPut(key) {
                if (runtimes.size >= MAX_WARM_RUNTIMES) {
                    val eldestKey = runtimes.keys.first()
                    runtimes.remove(eldestKey)?.release()
                }
                val config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = voice.modelAssetPath,
                            lexicon = lexiconPath,
                            tokens = voice.tokensAssetPath,
                            dataDir = espeakDataDir,
                        ),
                        numThreads = numThreads,
                        provider = "cpu",
                    ),
                )
                if (useAssets) OfflineTts(context.assets, config) else OfflineTts(null, config)
            }
        }
        val audio = tts.generateWithCallback(
            text = text,
            sid = voice.speakerId,
            speed = voice.speed,
            callback = SherpaCancelCallback { released || isCancelled() },
        )
        return SynthesizedAudio(audio.samples, audio.sampleRate)
    }

    override fun release() {
        val toRelease = synchronized(lock) {
            if (released) return
            released = true
            runtimes.values.toList().also { runtimes.clear() }
        }
        toRelease.forEach { runCatching { it.release() } }
    }

    private companion object {
        const val MAX_WARM_RUNTIMES = 2
    }
}

/**
 * Pluggable sherpa-onnx VITS/Piper backend for user-imported local models (single or multi-voice).
 */
class VitsPiperTtsBackend(
    override val descriptor: TtsModelDescriptor,
    private val dataDir: String = "",
    private val lexiconPath: String = "",
    private val useAssets: Boolean = false,
    private val numThreads: Int = 2,
) : TtsModelBackend {

    override fun createSession(context: Context): TtsSynthesisSession = MultiVoiceVitsSession(
        context = context,
        espeakDataDir = dataDir,
        lexiconPath = lexiconPath,
        useAssets = useAssets,
        numThreads = numThreads,
    )
}

/** Pluggable sherpa-onnx Kokoro multi-speaker backend for locally imported Kokoro packages. */
class KokoroTtsBackend(
    override val descriptor: TtsModelDescriptor,
    private val modelPath: String,
    private val voicesPath: String,
    private val tokensPath: String,
    private val dataDir: String = "",
    private val lexiconPath: String = "",
    private val useAssets: Boolean = false,
    private val numThreads: Int = 2,
) : TtsModelBackend {

    override fun createSession(context: Context): TtsSynthesisSession {
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = modelPath,
                    voices = voicesPath,
                    tokens = tokensPath,
                    dataDir = dataDir,
                    lexicon = lexiconPath,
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
                    callback = SherpaCancelCallback(isCancelled),
                )
                return SynthesizedAudio(audio.samples, audio.sampleRate)
            }

            override fun release() = tts.release()
        }
    }
}

/** Pluggable Supertonic multi-speaker backend (supports locally imported Supertonic directories). */
class SupertonicTtsBackend(
    override val descriptor: TtsModelDescriptor,
    private val rootDir: String,
    private val useAssets: Boolean = false,
    private val numThreads: Int = 2,
    private val numSteps: Int = 8,
) : TtsModelBackend {

    override fun createSession(context: Context): TtsSynthesisSession {
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = "$rootDir/duration_predictor.int8.onnx",
                    textEncoder = "$rootDir/text_encoder.int8.onnx",
                    vectorEstimator = "$rootDir/vector_estimator.int8.onnx",
                    vocoder = "$rootDir/vocoder.int8.onnx",
                    ttsJson = "$rootDir/tts.json",
                    unicodeIndexer = "$rootDir/unicode_indexer.bin",
                    voiceStyle = "$rootDir/voice.bin",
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
                val audio = tts.generateWithConfigAndCallback(
                    text = text,
                    config = GenerationConfig(
                        sid = voice.speakerId,
                        speed = voice.speed,
                        numSteps = numSteps,
                        extra = mapOf("lang" to language),
                    ),
                    callback = SherpaCancelCallback(isCancelled),
                )
                return SynthesizedAudio(audio.samples, audio.sampleRate)
            }

            override fun release() = tts.release()
        }
    }
}

/**
 * Concrete [Function1] implementation with an explicit `invoke([F)Ljava/lang/Integer;` method.
 * Kotlin 2.x + D8 synthetic lambdas only expose `invoke(Object): Object`, which causes
 * sherpa-onnx JNI (`GetMethodID("invoke", "([F)Ljava/lang/Integer;")`) to abort with `NoSuchMethodError`.
 */
internal class SherpaCancelCallback(
    private val isCancelled: () -> Boolean,
) : (FloatArray) -> Int {
    override fun invoke(samples: FloatArray): Int = if (isCancelled()) 0 else 1
}
