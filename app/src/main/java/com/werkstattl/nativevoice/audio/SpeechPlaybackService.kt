package com.werkstattl.nativevoice.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.PowerManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.werkstattl.nativevoice.MainActivity
import com.werkstattl.nativevoice.R
import com.werkstattl.nativevoice.viewmodel.ReadingSession
import com.werkstattl.nativevoice.viewmodel.TTSUiState
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** System transport controls for the same streaming AudioTrack used by the app. */
class SpeechPlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var media: MediaSession
    private lateinit var preparationLock: PowerManager.WakeLock
    private lateinit var openApp: PendingIntent
    // System UI associates removal events with the notification ID. A late stop for a
    // previous player must not end a new player started immediately after the final word.
    private val notificationId = nextNotification.incrementAndGet()
    private var observer: Job? = null
    private var pausedTimeout: Job? = null
    private var lastState: TTSUiState? = null
    private var attached: ReadingSession? = null
    private val reader get() = attached?.takeIf { it === ReadingSession.active }

    private val headphones = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) reader?.pause()
        }
    }

    private val controls = object : MediaSession.Callback() {
        override fun onPause() { reader?.pause() }
        override fun onPlay() { reader?.play() }
        override fun onStop() { reader?.stopAudio() }
        override fun onRewind() { reader?.skip(-SKIP_SECONDS) }
        override fun onFastForward() { reader?.skip(SKIP_SECONDS) }
        override fun onSkipToPrevious() = onRewind()
        override fun onSkipToNext() = onFastForward()

        override fun onSeekTo(pos: Long) {
            val session = reader ?: return
            val state = session.uiState.value
            val ms = pos.coerceIn(0L, state.durationMs)
            session.seekTo(if (ms == state.durationMs) state.playbackDuration else (ms * state.sampleRate / 1000).toInt())
        }

        override fun onCustomAction(action: String, extras: Bundle?) {
            when (action) {
                BACK -> onRewind()
                FORWARD -> onFastForward()
                STOP -> onStop()
            }
        }

        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val key = IntentCompat.getParcelableExtra(
                mediaButtonIntent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java
            )
            // Headsets often send previous/next even though a reading has no playlist.
            if (key?.action == KeyEvent.ACTION_DOWN) {
                when (key.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { onRewind(); return true }
                    KeyEvent.KEYCODE_MEDIA_NEXT -> { onFastForward(); return true }
                }
            }
            return super.onMediaButtonEvent(mediaButtonIntent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.playback_channel), NotificationManager.IMPORTANCE_LOW)
        )
        openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }, PendingIntent.FLAG_IMMUTABLE
        )
        media = MediaSession(this, "NativeVoice").apply {
            setCallback(controls)
            setSessionActivity(openApp)
            setPlaybackToLocal(SpeechAudioFocus.attributes)
        }
        preparationLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NativeVoice:SpeechPreparation")
            .apply { setReferenceCounted(false) }
        ContextCompat.registerReceiver(
            this, headphones, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = ReadingSession.active
        attached = session
        // A quick cancellation may beat service creation. Satisfy the foreground start
        // contract even then and immediately remove the notification.
        if (session == null) {
            startForeground(notificationId, notification(TTSUiState()))
            finish(startId)
            return START_NOT_STICKY
        }
        observer?.cancel()
        lastState = null
        observer = scope.launch {
            session.uiState.collect { state ->
                if (!state.mediaActive) {
                    finish(startId)
                } else {
                    render(state)
                }
            }
        }
        // Ignore an action from a dismissed player, even if Android just recreated the service.
        if (intent?.getIntExtra(OWNER, notificationId) != notificationId) return START_NOT_STICKY
        when (intent.action) {
            PAUSE -> session.pause()
            PLAY -> session.play()
            BACK -> controls.onRewind()
            FORWARD -> controls.onFastForward()
            STOP -> session.stopAudio()
        }
        return START_NOT_STICKY
    }

    private fun render(state: TTSUiState) {
        val previous = lastState
        val changed = previous == null ||
            previous.mediaDescription != state.mediaDescription ||
            previous.isPlaying != state.isPlaying || previous.playWhenReady != state.playWhenReady ||
            previous.isGenerating != state.isGenerating
        val durationChanged = previous?.playbackDuration != state.playbackDuration
        // Android extrapolates position while playing. Avoid Binder updates on every 50 ms tick.
        if (!changed && !durationChanged && previous != null &&
            previous.positionMs / 1000 == state.positionMs / 1000 &&
            state.positionMs >= previous.positionMs && state.isPlaying
        ) return
        if (previous == state) return
        lastState = state
        if (durationChanged || previous?.mediaDescription != state.mediaDescription) {
            media.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, getString(R.string.app_name))
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, state.mediaDescription)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, state.durationMs)
                    .build()
            )
        }
        val mode = when {
            state.playWhenReady -> PlaybackState.STATE_BUFFERING
            state.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        media.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_STOP
                )
                .setState(mode, state.positionMs, if (state.isPlaying) 1f else 0f)
                .setBufferedPosition(state.durationMs)
                .addCustomAction(BACK, getString(R.string.skip_back), R.drawable.ic_back_15)
                .addCustomAction(FORWARD, getString(R.string.skip_forward), R.drawable.ic_forward_15)
                .addCustomAction(STOP, getString(R.string.stop), R.drawable.ic_stop)
                .build()
        )
        if (!media.isActive) media.isActive = true
        if (changed) {
            startForeground(notificationId, notification(state))
            // AudioTrack handles output. Only local inference needs an extra CPU lock.
            if (state.isGenerating && !preparationLock.isHeld) preparationLock.acquire(10 * 60_000L)
            if (!state.isGenerating && preparationLock.isHeld) preparationLock.release()
            pausedTimeout?.cancel()
            if (!state.isPlaying && !state.isGenerating) {
                pausedTimeout = scope.launch {
                    delay(10 * 60_000L)
                    reader?.endMediaControls()
                }
            }
        }
    }

    private fun command(action: String): PendingIntent = PendingIntent.getService(
        this, notificationId,
        Intent(this, SpeechPlaybackService::class.java).setAction(action).putExtra(OWNER, notificationId),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun button(action: String, label: Int, icon: Int) = Notification.Action.Builder(
        Icon.createWithResource(this, icon), getString(label), command(action)
    ).build()

    private fun notification(state: TTSUiState): Notification {
        // Never send the text being read to lock screens, watches or car displays.
        val playing = state.isPlaying || state.playWhenReady
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_speech)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(state.mediaDescription.ifEmpty { getString(R.string.preparing_speech) })
            .setContentIntent(openApp)
            .setDeleteIntent(command(STOP))
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setStyle(Notification.MediaStyle().setMediaSession(media.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .addAction(button(BACK, R.string.skip_back, R.drawable.ic_back_15))
            .addAction(
                if (playing) button(PAUSE, R.string.pause, android.R.drawable.ic_media_pause)
                else button(PLAY, R.string.play, android.R.drawable.ic_media_play)
            )
            .addAction(button(FORWARD, R.string.skip_forward, R.drawable.ic_forward_15))
            .addAction(button(STOP, R.string.stop, R.drawable.ic_stop))
            .build()
    }

    private fun finish(startId: Int) {
        attached = null
        observer?.cancel()
        pausedTimeout?.cancel()
        if (preparationLock.isHeld) preparationLock.release()
        media.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
        media.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        reader?.stopAudio()
    }

    override fun onDestroy() {
        reader?.stopAudio()
        attached = null
        scope.cancel()
        unregisterReceiver(headphones)
        if (preparationLock.isHeld) preparationLock.release()
        media.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?) = null

    private val TTSUiState.durationMs get() = playbackDuration * 1000L / sampleRate
    private val TTSUiState.positionMs get() = playbackPosition * 1000L / sampleRate

    internal companion object {
        const val SKIP_SECONDS = 15
        private const val CHANNEL = "speech_playback"
        private val nextNotification = AtomicInteger()
        private const val OWNER = "nativevoice.notification"
        private const val BACK = "nativevoice.back"
        private const val FORWARD = "nativevoice.forward"
        private const val PLAY = "nativevoice.play"
        private const val PAUSE = "nativevoice.pause"
        private const val STOP = "nativevoice.stop"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SpeechPlaybackService::class.java))
        }
    }
}
