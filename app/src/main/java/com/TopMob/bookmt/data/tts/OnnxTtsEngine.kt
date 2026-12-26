package com.TopMob.bookmt.data.tts

import android.content.*
import android.media.*
import android.os.Build
import androidx.core.content.ContextCompat
import com.TopMob.bookmt.R
import com.TopMob.bookmt.core.common.DispatcherProvider
import com.TopMob.bookmt.domain.model.*
import com.TopMob.bookmt.domain.tts.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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
    private var renderer: SpeechRenderer? = null
    @Volatile private var runtimeGeneration = 0L
    private var assignment: VoiceAssignment? = null
    @Volatile private var stopped = true
    @Volatile private var paused = false
    private val audioLock = Any()
    private var track: AudioTrack? = null
    private var trackFramesWritten = 0L
    private var trackPlaybackSpeed = 1f
    private data class PhraseStart(val frame: Long, val segment: TextSegment, val voiceId: String)
    private val pendingStarts = ArrayDeque<PhraseStart>()
    private val positionUpdates = Channel<Unit>(Channel.CONFLATED)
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
                if (renderer != null && activeBackend?.descriptor?.id != nextBackend.descriptor.id) {
                    renderer?.release()
                    renderer = null
                }
                activeBackend = nextBackend
                if (renderer == null) {
                    renderer = SpeechRenderer(nextBackend.createSession(context), { stopped }) {
                        context.getString(R.string.tts_error_empty_audio)
                    }
                }
                ensureRunning()
            } catch (e: Throwable) {
                renderer?.release()
                renderer = null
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
                val activeRenderer = checkNotNull(renderer) { context.getString(R.string.tts_error_not_prepared) }
                val voices = checkNotNull(assignment)
                val bookId = state.value.bookId
                coroutineScope {
                    val tracker = launch { followPlayback() }
                    try {
                        val narration = activeRenderer.narrate(segments, voices, bookId, ::awaitUnpaused)
                        narration.bufferForPlayback(dispatchers.default).collect { queued ->
                            awaitUnpaused()
                            val current = activeRenderer.current(queued) ?: return@collect
                            val audio = current.audio
                            play(audio.samples, audio.sampleRate, current.playbackSpeed, current.segment, current.voice.id)
                            ensureRunning()
                        }
                        drainTrack()
                    } finally {
                        tracker.cancel()
                    }
                }
                ensureRunning()
                mutableState.update { it.copy(status = TtsStatus.IDLE, currentSegment = null) }
            } catch (e: Throwable) {
                if (e !is CancellationException) {
                    renderer?.release()
                    renderer = null
                }
                fail(e)
                throw e
            }
            finally {
                synchronized(audioLock) {
                    track?.release()
                    track = null
                    pendingStarts.clear()
                    trackFramesWritten = 0L
                    trackPlaybackSpeed = 1f
                }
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
                3 * AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT),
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
            pendingStarts.clear()
            trackFramesWritten = 0L
            trackPlaybackSpeed = 1f
            if (Build.VERSION.SDK_INT >= 31) newTrack.setStartThresholdInFrames(1)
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
        var written = 0
        while (written < samples.size) {
            awaitUnpaused()
            val count = synchronized(audioLock) {
                if (paused || stopped || track !== output) return@synchronized 0
                val n = output.write(samples, written,
                    minOf(4096, samples.size - written), AudioTrack.WRITE_NON_BLOCKING)
                if (n > 0) {
                    if (written == 0) {
                        pendingStarts.addLast(PhraseStart(trackFramesWritten, segment, voiceId))
                        positionUpdates.trySend(Unit)
                    }
                    trackFramesWritten += n
                }
                n
            }
            check(count >= 0) { context.getString(R.string.tts_error_playback, count) }
            written += count
            if (count == 0) delay(10)
        }
    }

    private suspend fun followPlayback() {
        for (update in positionUpdates) {
            do {
                awaitUnpaused()
                val pending = synchronized(audioLock) {
                    if (!paused && !stopped) track?.let(::publishPosition)
                    pendingStarts.isNotEmpty()
                }
                if (pending) delay(10)
            } while (pending)
        }
    }

    private fun publishPosition(output: AudioTrack): Long {
        val head = output.playbackHeadPosition.toLong() and 0xffffffffL
        while (pendingStarts.isNotEmpty() && pendingStarts.first().frame < head) {
            val phrase = pendingStarts.removeFirst()
            mutableState.update {
                it.copy(status = TtsStatus.PLAYING, activeVoiceId = phrase.voiceId,
                    currentSegment = phrase.segment, currentOffset = phrase.segment.startOffset)
            }
        }
        return head
    }

    /** Drain the streaming buffer once at the end of playback so the last phrase is not clipped. */
    private suspend fun drainTrack() {
        val (output, targetHead) = synchronized(audioLock) { track to trackFramesWritten }
        if (output == null || targetHead <= 0L) return
        val silence = FloatArray(4096)
        var padding = synchronized(audioLock) { if (track === output) output.bufferSizeInFrames else 0 }
        while (true) {
            awaitUnpaused()
            val head = synchronized(audioLock) {
                if (stopped || track !== output) return@synchronized -1L
                if (paused) return@synchronized 0L
                val played = publishPosition(output)
                if (played < targetHead && padding > 0) {
                    val count = output.write(silence, 0, minOf(padding, silence.size), AudioTrack.WRITE_NON_BLOCKING)
                    check(count >= 0) { context.getString(R.string.tts_error_playback, count) }
                    padding -= count
                }
                played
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
                    renderer?.release()
                    renderer = null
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

private const val STARTUP_COVERAGE_MS = 3000L
private const val MAX_STARTUP_WAIT_MS = 1500L

internal fun Flow<RenderedSpeech>.bufferForPlayback(dispatcher: CoroutineDispatcher): Flow<RenderedSpeech> = flow {
    val nextReady = CompletableDeferred<Unit>()
    this@bufferForPlayback.withIndex()
        .onEach { if (it.index == 1) nextReady.complete(Unit) }
        .onCompletion { nextReady.complete(Unit) }
        .buffer(2)
        .flowOn(dispatcher)
        .collect { (index, speech) ->
            if (index == 0 && !nextReady.isCompleted) {
                val durationMs = (speech.audio.samples.size * 1000.0 / speech.audio.sampleRate / speech.playbackSpeed).toLong()
                val waitMs = (STARTUP_COVERAGE_MS - durationMs).coerceAtMost(MAX_STARTUP_WAIT_MS)
                if (waitMs > 0) withTimeoutOrNull(waitMs) { nextReady.await() }
            }
            emit(speech)
        }
}

data class SpeechClause(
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
