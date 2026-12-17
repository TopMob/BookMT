package com.TopMob.bookmt.data.tts

import android.content.*
import android.media.*
import android.os.Build
import androidx.core.content.ContextCompat
import com.TopMob.bookmt.R
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.tts.*
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Offline neural synthesis backed by a pluggable [TtsModelBackend]. Never delegates to Android TTS or downloads models. */
class OnnxTtsEngine(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val backendResolver: (VoiceProfile) -> TtsModelBackend = { BundledTeraTtsBackend() },
) : TtsEngine {
    constructor(
        context: Context,
        dispatchers: DispatcherProvider,
        backend: TtsModelBackend,
    ) : this(context, dispatchers, { backend })

    private val mutableState = MutableStateFlow(TtsPlaybackState())
    override val state = mutableState.asStateFlow()
    private val nativeMutex = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + dispatchers.default)
    private var activeBackend: TtsModelBackend? = null
    private var session: TtsSynthesisSession? = null
    @Volatile private var runtimeGeneration = 0L
    private var assignment: VoiceAssignment? = null
    @Volatile private var stopped = true
    @Volatile private var paused = false
    private val audioLock = Any()
    // 16 MiB of float PCM, also bound the number of short cached phrases.
    private val audioCache = LinkedHashMap<CachedAudioKey, SynthesizedAudio>(8, 0.75f, true)
    private fun cacheAudio(key: CachedAudioKey, audio: SynthesizedAudio) = synchronized(audioCache) {
        val maxSamples = 16 * 1024 * 1024 / Float.SIZE_BYTES
        if (audio.samples.size > maxSamples) return@synchronized
        audioCache[key] = audio
        var size = audioCache.values.sumOf { it.samples.size }
        val oldest = audioCache.values.iterator()
        while (audioCache.size > 6 || size > maxSamples) {
            size -= oldest.next().samples.size
            oldest.remove()
        }
    }
    private var track: AudioTrack? = null
    private var trackFramesWritten = 0L
    private var trackPlaybackSpeed = 1f
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focusPolicy = SpeechFocusPolicy()
    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (focusPolicy.transientLoss(state.value.status)) pausePlayback()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (focusPolicy.gain()) resume()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                pause()
            }
        }
    }
    private var focusRequest: AudioFocusRequest? = null
    private var receiverRegistered = false
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { pause() }
    }

    override suspend fun availableVoices() =
        (activeBackend ?: backendResolver(DefaultVoices.female)).descriptor.voices

    override suspend fun prepare(assignment: VoiceAssignment, bookId: Long?) = withContext(dispatchers.default) {
        if (state.value.status.isActive) stop()
        nativeMutex.withLock {
            runtimeGeneration++
            stopped = false
            paused = false
            focusPolicy.cancelResume()
            this@OnnxTtsEngine.assignment = assignment
            mutableState.value = TtsPlaybackState(status = TtsStatus.PREPARING, activeVoiceId = assignment.narrator.id,
                bookId = bookId, sessionId = runtimeGeneration)
            try {
                val serviceIntent = Intent(context, TtsPlaybackService::class.java)
                    .putExtra(TtsPlaybackService.SESSION_ID, runtimeGeneration)
                ContextCompat.startForegroundService(context, serviceIntent)
                withTimeout(10_000) { TtsPlaybackService.readySession.first { it == runtimeGeneration } }
                ensureRunning()
                val nextBackend = backendResolver(assignment.narrator)
                if (session != null && activeBackend?.descriptor?.id != nextBackend.descriptor.id) {
                    session?.release()
                    session = null
                    synchronized(audioCache) { audioCache.clear() }
                }
                activeBackend = nextBackend
                if (session == null) session = nextBackend.createSession(context)
                ensureRunning()
            } catch (e: Throwable) {
                session?.release()
                session = null
                fail(e)
                throw e
            }
        }
    }

    override suspend fun speak(segments: List<TextSegment>) = speak(segments.asFlow())

    override suspend fun speak(segments: Flow<TextSegment>) = withContext(dispatchers.default) {
        nativeMutex.withLock {
            try {
                ensureRunning()
                check(requestFocus()) { context.getString(R.string.tts_error_audio_focus) }
                ContextCompat.registerReceiver(context, noisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
                receiverRegistered = true
                val activeSession = checkNotNull(session) { context.getString(R.string.tts_error_not_prepared) }
                val voices = checkNotNull(assignment)
                // Bound prefetched passages and keep all native calls on one producer.
                segments.mapNotNull { segment ->
                    val normalized = SpeechTextNormalizer.normalize(segment.text)
                    if (normalized.text.none(Char::isLetterOrDigit)) null else segment to normalized
                }.map { (segment, normalized) ->
                    awaitUnpaused()
                    val voice = voices.voiceFor(segment.role)
                    val speedSplit = SpeechAudio.splitSpeed(voice.speed)
                    val cacheKey = CachedAudioKey(
                        startOffset = segment.startOffset,
                        text = normalized.text,
                        voiceId = voice.id,
                        speed = speedSplit.synthesisSpeed,
                        pauseAfterMs = segment.pauseAfterMs,
                    )
                    val cached = synchronized(audioCache) { audioCache[cacheKey] }
                    if (cached != null) {
                        return@map Triple(segment, cached, speedSplit.playbackSpeed)
                    }
                    val job = currentCoroutineContext()[Job]!!
                    val clauses = if (activeBackend?.descriptor?.kind == TtsModelKind.TERATTS) {
                        teraClauses(normalized.text, segment.pauseAfterMs)
                    } else {
                        splitIntoSpeechClauses(normalized.text, segment.pauseAfterMs)
                    }
                    var sampleRate = 0
                    val renderedChunks = ArrayList<FloatArray>(clauses.size)
                    val synthVoice = voice.copy(speed = speedSplit.synthesisSpeed)
                    for (clause in clauses) {
                        val audio = activeSession.synthesize(
                            text = clause.text,
                            voice = synthVoice,
                            language = normalized.language,
                        ) { stopped || !job.isActive }
                        ensureRunning()
                        if (audio.samples.isNotEmpty()) {
                            sampleRate = audio.sampleRate
                            val scaledPause = (clause.pauseAfterMs / speedSplit.synthesisSpeed).toInt()
                            val trimmed = SpeechAudio.trimAndPad(
                                samples = audio.samples,
                                rate = audio.sampleRate,
                                pauseMs = scaledPause,
                            )
                            val speechSamples = (trimmed.size - (audio.sampleRate.toLong() * scaledPause.coerceIn(0, 3000) / 1000).toInt()).coerceAtLeast(0)
                            SpeechAudio.normalizeLoudness(trimmed, speechSamples)
                            renderedChunks += trimmed
                        }
                    }
                    check(renderedChunks.isNotEmpty() && sampleRate > 0) {
                        context.getString(R.string.tts_error_empty_audio)
                    }
                    val combined = if (renderedChunks.size == 1) {
                        renderedChunks[0]
                    } else {
                        val total = renderedChunks.sumOf { it.size }
                        FloatArray(total).also { out ->
                            var pos = 0
                            for (chunk in renderedChunks) {
                                chunk.copyInto(out, pos)
                                pos += chunk.size
                            }
                        }
                    }
                    val synthesized = SynthesizedAudio(combined, sampleRate)
                    cacheAudio(cacheKey, synthesized)
                    Triple(segment, synthesized, speedSplit.playbackSpeed)
                }.buffer(2).flowOn(dispatchers.default).collect { (segment, audio, playbackSpeed) ->
                    awaitUnpaused()
                    play(audio.samples, audio.sampleRate, playbackSpeed, segment, voices.voiceFor(segment.role).id)
                    ensureRunning()
                }
                drainTrack()
                mutableState.update { it.copy(status = TtsStatus.IDLE, currentSegment = null) }
            } catch (e: Throwable) {
                if (e !is CancellationException) {
                    session?.release()
                    session = null
                }
                fail(e)
                throw e
            }
            finally {
                synchronized(audioLock) { track?.release(); track = null; trackFramesWritten = 0L; trackPlaybackSpeed = 1f }
                if (receiverRegistered) { context.unregisterReceiver(noisyReceiver); receiverRegistered = false }
                abandonFocus()
                releaseWhenIdle(30_000)
            }
        }
    }

    private fun getOrCreateTrack(sampleRate: Int): AudioTrack {
        synchronized(audioLock) {
            val existing = track
            if (existing != null && existing.sampleRate == sampleRate && existing.state == AudioTrack.STATE_INITIALIZED) {
                return existing
            }
            try { existing?.release() } catch (_: Exception) {}
            val bufferBytes = maxOf(
                AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT),
                sampleRate / 2 * 4
            )
            val newTrack = AudioTrack.Builder().setAudioAttributes(attributes)
                .setAudioFormat(
                    AudioFormat.Builder().setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferBytes)
                .build()
            track = newTrack
            trackFramesWritten = 0L
            trackPlaybackSpeed = 1f
            return newTrack
        }
    }

    private suspend fun play(
        samples: FloatArray, sampleRate: Int, playbackSpeed: Float, segment: TextSegment, voiceId: String,
    ) {
        val output = getOrCreateTrack(sampleRate)
        check(output.state == AudioTrack.STATE_INITIALIZED) { context.getString(R.string.tts_error_audio_output) }
        awaitUnpaused()
        synchronized(audioLock) {
            if (!paused && !stopped) {
                if (kotlin.math.abs(trackPlaybackSpeed - playbackSpeed) > 0.005f) {
                    output.playbackParams = PlaybackParams().setSpeed(playbackSpeed).setPitch(1.0f)
                    trackPlaybackSpeed = output.playbackParams.speed
                }
                if (output.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    output.play()
                }
            }
        }
        // Keep feeding the track while the previous phrase drains. Do not advance the
        // highlight or persisted position until the head actually reaches this phrase.
        val firstFrame = synchronized(audioLock) { trackFramesWritten }
        var published = false
        var written = 0
        while (written < samples.size || !published) {
            awaitUnpaused()
            val count = synchronized(audioLock) {
                if (paused || stopped || track !== output) return@synchronized 0
                val n = if (written == samples.size) 0 else output.write(samples, written,
                    minOf(4096, samples.size - written), AudioTrack.WRITE_NON_BLOCKING)
                if (n > 0) trackFramesWritten += n
                if (!published && trackFramesWritten > firstFrame &&
                    (output.playbackHeadPosition.toLong() and 0xffffffffL) >= firstFrame) {
                    published = true
                    mutableState.update {
                        it.copy(status = TtsStatus.PLAYING, activeVoiceId = voiceId,
                            currentSegment = segment, currentOffset = segment.startOffset)
                    }
                }
                n
            }
            check(count >= 0) { context.getString(R.string.tts_error_playback, count) }
            written += count
            if (count == 0) delay(10)
        }
    }

    /** Drain the streaming buffer once at the end of playback so the last phrase is not clipped. */
    private suspend fun drainTrack() {
        val (output, targetHead) = synchronized(audioLock) { track to trackFramesWritten }
        if (output == null || targetHead <= 0L) return
        while (true) {
            awaitUnpaused()
            val head = synchronized(audioLock) {
                if (stopped || track !== output) -1L else output.playbackHeadPosition.toLong() and 0xffffffffL
            }
            if (head < 0L || head >= targetHead) break
            delay(15)
        }
    }

    private suspend fun ensureRunning() {
        currentCoroutineContext().ensureActive()
        if (stopped) throw CancellationException("Read aloud stopped")
    }
    private suspend fun awaitUnpaused() {
        ensureRunning()
        while (paused) { delay(50); ensureRunning() }
    }
    override fun pause() {
        focusPolicy.cancelResume()
        pausePlayback()
    }
    private fun pausePlayback() {
        if (stopped || !state.value.status.isRunning) return
        paused = true
        synchronized(audioLock) { track?.pause() }
        mutableState.update { it.copy(status = TtsStatus.PAUSED) }
    }
    override fun resume() {
        focusPolicy.cancelResume()
        if (stopped || !paused || !requestFocus()) return
        paused = false
        synchronized(audioLock) { track?.play() }
        mutableState.update { it.copy(status = if (track == null) TtsStatus.PREPARING else TtsStatus.PLAYING) }
    }
    override fun stop() {
        stopped = true
        paused = false
        focusPolicy.cancelResume()
        synchronized(audioLock) {
            try {
                track?.pause()
                track?.flush()
                track?.release()
            } catch (_: Exception) {}
            track = null
            trackFramesWritten = 0L
            trackPlaybackSpeed = 1f
        }
        mutableState.update { it.copy(status = TtsStatus.STOPPED, currentSegment = null) }
        releaseWhenIdle(30_000)
    }
    override fun release() {
        stop()
        releaseWhenIdle(0)
    }

    private fun releaseWhenIdle(delayMs: Long) {
        val generation = runtimeGeneration
        cleanupScope.launch {
            delay(delayMs)
            nativeMutex.withLock {
                // A new reader may have started before asynchronous cleanup acquires the lock.
                if (generation == runtimeGeneration && !state.value.status.isActive) {
                    session?.release()
                    session = null
                    synchronized(audioCache) { audioCache.clear() }
                }
            }
        }
    }
    private fun fail(error: Throwable) {
        stopped = true
        mutableState.update { it.copy(status = if (error is CancellationException) TtsStatus.STOPPED else TtsStatus.ERROR,
            errorMessage = if (error is CancellationException) null else error.message ?: context.getString(R.string.tts_error_generic),
            currentSegment = null) }
    }
    @Suppress("DEPRECATION")
    private fun requestFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= 26) {
            val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusListener, android.os.Handler(android.os.Looper.getMainLooper()))
                .build().also { focusRequest = it }
            audioManager.requestAudioFocus(request)
        } else audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }
    @Suppress("DEPRECATION")
    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) focusRequest?.let(audioManager::abandonAudioFocusRequest)
        else audioManager.abandonAudioFocus(focusListener)
    }
    companion object {
        /** Shared with the native smoke test to exercise the exact packaged configuration. */
        fun createBundledSession(context: Context): TtsSynthesisSession =
            BundledTeraTtsBackend().createSession(context)
    }
}

private data class CachedAudioKey(
    val startOffset: Int,
    val text: String,
    val voiceId: String,
    val speed: Float,
    val pauseAfterMs: Int,
)

/** Expanding dates and amounts can exceed the original source segment limit. */
internal fun teraClauses(text: String, finalPauseMs: Int): List<SpeechClause> {
    val result = mutableListOf<SpeechClause>()
    var start = 0
    while (text.length - start > 240) {
        val space = text.lastIndexOf(' ', start + 240)
        val end = if (space > start) space else text.indexOf(' ', start + 240)
        if (end < 0) break
        result += SpeechClause(text.substring(start, end), 100)
        start = end + 1
    }
    result += SpeechClause(text.substring(start), finalPauseMs)
    return result
}

internal data class SpeechClause(
    val text: String,
    val pauseAfterMs: Int,
)

/**
 * Splits a normalized sentence/segment into prosodic clauses so comma, colon, semicolon, dash,
 * and inline sentence boundaries receive reliable acoustic pauses while UI highlighting remains
 * anchored to the parent [TextSegment].
 */
internal fun splitIntoSpeechClauses(text: String, finalPauseMs: Int): List<SpeechClause> {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return emptyList()

    val rawClauses = ArrayList<Pair<String, Int>>(4)
    var clauseStart = 0
    var i = 0
    val len = trimmed.length

    while (i < len) {
        val c = trimmed[i]

        // Inline dash ("слово — слово") after spoken words.
        if ((c == '—' || c == '–') && i > clauseStart && trimmed[i - 1].isWhitespace()) {
            val left = trimmed.substring(clauseStart, i).trim()
            var afterDash = i + 1
            while (afterDash < len && trimmed[afterDash].isWhitespace()) afterDash++
            val hasRightWords = afterDash < len && trimmed.substring(afterDash).any(Char::isLetterOrDigit)
            if (left.any(Char::isLetterOrDigit) && hasRightWords) {
                val withComma = if (left.last() in ",:;!?….—–") left else "$left,"
                rawClauses += withComma to 240
                clauseStart = afterDash
                i = afterDash
                continue
            }
        }

        if (c in ",:;!?….") {
            var end = i + 1
            while (end < len && trimmed[end] in ".!?…\"'»«”’‘›‹)]}") end++
            val isBoundary = end == len || trimmed[end].isWhitespace()
            if (isBoundary) {
                val left = trimmed.substring(clauseStart, end).trim()
                var nextStart = end
                while (nextStart < len && trimmed[nextStart].isWhitespace()) nextStart++
                val hasRightWords = nextStart < len && trimmed.substring(nextStart).any(Char::isLetterOrDigit)
                if (left.any(Char::isLetterOrDigit) && hasRightWords) {
                    val letters = left.count(Char::isLetterOrDigit)
                    val pause = when (c) {
                        ',' -> if (letters <= 4) 140 else 190
                        ';', ':' -> 260
                        '.', '!', '?', '…' -> 310
                        else -> 180
                    }
                    rawClauses += left to pause
                    clauseStart = nextStart
                    i = nextStart
                    continue
                }
            }
        }
        i++
    }

    val tail = trimmed.substring(clauseStart).trim()
    if (tail.any(Char::isLetterOrDigit)) {
        rawClauses += tail to finalPauseMs
    } else if (rawClauses.isNotEmpty()) {
        val last = rawClauses.removeAt(rawClauses.lastIndex)
        val mergedText = if (tail.isEmpty()) last.first else "${last.first} $tail"
        rawClauses += mergedText to finalPauseMs
    } else {
        return listOf(SpeechClause(trimmed, finalPauseMs))
    }

    return rawClauses.mapIndexed { index, (clauseText, pause) ->
        SpeechClause(
            text = clauseText,
            pauseAfterMs = if (index == rawClauses.lastIndex) finalPauseMs else pause,
        )
    }
}
