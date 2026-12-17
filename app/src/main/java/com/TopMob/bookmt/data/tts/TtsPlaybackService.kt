package com.TopMob.bookmt.data.tts

import android.app.*
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.content.pm.ServiceInfo
import androidx.core.app.ServiceCompat
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.TopMob.bookmt.MainActivity
import com.TopMob.bookmt.R
import com.TopMob.bookmt.domain.tts.TtsEngine
import com.TopMob.bookmt.domain.tts.TtsStatus
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

/** Keeps local speech alive while the reader is backgrounded or the screen is off. */
@AndroidEntryPoint
class TtsPlaybackService : Service() {
    @Inject lateinit var engine: TtsEngine
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private lateinit var wakeLock: PowerManager.WakeLock
    private var stoppedNormally = false
    private var servingSession = 0L

    // SystemUI can finish dismissing an old notification after the next book starts.
    // Its media token, notification key and action intents must all belong to the same session.
    private val notificationId get() = 701 + (servingSession % 1_000_000_000L).toInt()

    private fun bindSession(id: Long) {
        if (::session.isInitialized) {
            if (servingSession == id) return
            session.release()
        }
        servingSession = id
        session = MediaSession(this, "BookMT speech").apply {
            setCallback(object : MediaSession.Callback() {
                private fun current() = engine.state.value.sessionId == id && engine.state.value.status.isActive
                override fun onPlay() { if (current()) engine.resume() }
                override fun onPause() { if (current()) engine.pause() }
                override fun onStop() { if (current()) engine.stop() }
            })
            isActive = true
        }
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel(
            CHANNEL, getString(R.string.tts_title), NotificationManager.IMPORTANCE_LOW))
        bindSession(engine.state.value.sessionId)
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BookMT:ReadAloud")
        startPlaybackForeground(engine.state.value.status)
        scope.launch {
            engine.state.collect { state ->
                if (state.sessionId != servingSession && state.status.isActive) {
                    bindSession(state.sessionId)
                    startPlaybackForeground(state.status)
                }
                val active = state.status == TtsStatus.PLAYING || state.status == TtsStatus.PREPARING
                // Continuous user-started playback; safety timeout of 60 minutes prevents leaks.
                if (active && !wakeLock.isHeld) wakeLock.acquire(60 * 60 * 1000L)
                if (!active && wakeLock.isHeld) wakeLock.release()
                if (state.status in STOPPED_STATUSES) {
                    stoppedNormally = true
                    readySession.value = 0L
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    session.setPlaybackState(PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)
                        .setState(if (state.status == TtsStatus.PAUSED) PlaybackState.STATE_PAUSED
                            else if (state.status == TtsStatus.PREPARING) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PLAYING,
                            PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
                    manager.notify(notificationId, notification(state.status))
                }
            }
        }
    }

    private fun startPlaybackForeground(status: TtsStatus) {
        val notif = notification(status)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, notificationId, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(notificationId, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == null) {
            val state = engine.state.value
            val requested = intent?.getLongExtra(SESSION_ID, 0L) ?: 0L
            val isPlaybackActive = state.status in ACTIVE_STATUSES
            // Android 8.0+ requires startForeground within 5 seconds of startForegroundService
            bindSession(state.sessionId)
            startPlaybackForeground(state.status)
            if (isPlaybackActive) {
                stoppedNormally = false
                if (requested == state.sessionId) {
                    readySession.value = requested
                }
            } else {
                stoppedNormally = true
                readySession.value = 0L
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (intent?.getLongExtra(SESSION_ID, -1L) != engine.state.value.sessionId) return START_NOT_STICKY
        when (intent.action) {
            PAUSE -> engine.pause()
            RESUME -> engine.resume()
            STOP -> engine.stop()
        }
        return START_NOT_STICKY
    }

    private fun notification(status: TtsStatus): Notification {
        val paused = status == TtsStatus.PAUSED
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(name: String) = PendingIntent.getService(this, notificationId,
            Intent(this, TtsPlaybackService::class.java).setAction(name).putExtra(SESSION_ID, servingSession),
            PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder
            .setSmallIcon(R.drawable.ic_stat_speech)
            .setContentTitle(getString(R.string.tts_title))
            .setContentText(getString(if (paused) R.string.tts_paused else if (status == TtsStatus.PREPARING)
                R.string.tts_preparing else R.string.tts_playing))
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause),
                getString(if (paused) R.string.tts_resume else R.string.tts_pause), action(if (paused) RESUME else PAUSE)).build())
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,
                android.R.drawable.ic_menu_close_clear_cancel), getString(R.string.reader_stop_tts), action(STOP)).build())
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        engine.stop()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        readySession.compareAndSet(servingSession, 0L)
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        session.release()
        if (!stoppedNormally && servingSession == engine.state.value.sessionId &&
            engine.state.value.status in ACTIVE_STATUSES) engine.stop()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val SESSION_ID = "speechSessionId"
        val readySession = MutableStateFlow(0L)
        private val STOPPED_STATUSES = setOf(TtsStatus.IDLE, TtsStatus.STOPPED, TtsStatus.ERROR)
        private val ACTIVE_STATUSES = setOf(TtsStatus.PLAYING, TtsStatus.PREPARING, TtsStatus.PAUSED)
        private const val CHANNEL = "offline_speech"
        private const val PAUSE = "com.TopMob.bookmt.tts.PAUSE"
        private const val RESUME = "com.TopMob.bookmt.tts.RESUME"
        private const val STOP = "com.TopMob.bookmt.tts.STOP"
    }
}
