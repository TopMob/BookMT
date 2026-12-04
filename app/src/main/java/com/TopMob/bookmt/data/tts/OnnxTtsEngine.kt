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
    private val backendResolver: (VoiceProfile) -> TtsModelBackend = { BundledPiperPairBackend() },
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
    private var track: AudioTrack? = null
    private var trackFramesWritten = 0L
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
                ContextCompat.startForegroundService(context, Intent(context, TtsPlaybackService::class.java))
                withTimeout(10_000) { TtsPlaybackService.ready.first { it } }
                ensureRunning()
                val nextBackend = backendResolver(assignment.narrator)
                if (session != null && activeBackend?.descriptor?.id != nextBackend.descriptor.id) {
                    session?.release()
                    session = null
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
                    val job = currentCoroutineContext()[Job]!!
                    val audio = activeSession.synthesize(
                        text = normalized.text,
                        voice = voice,
                        language = normalized.language,
                    ) { stopped || !job.isActive }
                    ensureRunning()
                    check(audio.samples.isNotEmpty()) { context.getString(R.string.tts_error_empty_audio) }
                    segment to audio
                }.buffer(2).flowOn(dispatchers.default).collect { (segment, audio) ->
                    awaitUnpaused()
                    mutableState.update { it.copy(activeVoiceId = voices.voiceFor(segment.role).id,
                        currentSegment = segment, currentOffset = segment.startOffset) }
                    play(SpeechAudio.trimAndPad(audio.samples, audio.sampleRate, segment.pauseAfterMs), audio.sampleRate)
                    ensureRunning()
                }
                drainTrack()
                mutableState.update { it.copy(status = TtsStatus.IDLE, currentSegment = null) }
            } catch (e: Throwable) { fail(e); throw e }
            finally {
                synchronized(audioLock) { track?.release(); track = null; trackFramesWritten = 0L }
                if (receiverRegistered) { context.unregisterReceiver(noisyReceiver); receiverRegistered = false }
                abandonFocus()
                session?.release()
                session = null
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
                sampleRate / 5 * 4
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
            return newTrack
        }
    }

    private suspend fun play(samples: FloatArray, sampleRate: Int) {
        val output = getOrCreateTrack(sampleRate)
        check(output.state == AudioTrack.STATE_INITIALIZED) { context.getString(R.string.tts_error_audio_output) }
        awaitUnpaused()
        synchronized(audioLock) {
            if (!paused && !stopped && output.playState != AudioTrack.PLAYSTATE_PLAYING) {
                output.play()
            }
        }
        mutableState.update { it.copy(status = if (paused) TtsStatus.PAUSED else TtsStatus.PLAYING) }
        var written = 0
        while (written < samples.size) {
            awaitUnpaused()
            val count = synchronized(audioLock) {
                if (paused || stopped || track !== output) 0 else output.write(samples, written,
                    minOf(4096, samples.size - written), AudioTrack.WRITE_NON_BLOCKING).also {
                    if (it > 0) trackFramesWritten += it
                }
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
        }
        mutableState.update { it.copy(status = TtsStatus.STOPPED, currentSegment = null) }
    }
    override fun release() {
        stop()
        val generation = runtimeGeneration
        cleanupScope.launch {
            nativeMutex.withLock {
                // A new reader may have started before asynchronous cleanup acquires the lock.
                if (generation == runtimeGeneration) { session?.release(); session = null }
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
        fun createBundledRuntime(
            context: Context,
            voice: VoiceProfile = DefaultVoices.female,
        ): OfflineTts = BundledPiperPairBackend.createRuntime(context, voice)
    }
}
