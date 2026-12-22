package org.bobine.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.content.ContextCompat

/**
 * The film's audio focus, taken as a film's ([AudioAttributes.USAGE_MEDIA],
 * [AudioAttributes.CONTENT_TYPE_MOVIE]) and given back by [abandon]; its changes go to [onChange].
 */
class AudioFocus(context: Context, onChange: (Int) -> Unit) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
        )
        // A notification's sound lowers the film's, the system doing it: no pause for a ping.
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener(AudioManager.OnAudioFocusChangeListener { onChange(it) }, Handler(Looper.getMainLooper()))
        .build()

    /** Whether the focus was given: refused (a call goes on), the film does not play over it. */
    fun take(): Boolean = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    fun abandon() {
        audio.abandonAudioFocusRequest(request)
    }
}

/** Headphones unplugged or a Bluetooth headset gone ([AudioManager.ACTION_AUDIO_BECOMING_NOISY]), until [stop]. */
class Noisy(private val context: Context, onNoisy: () -> Unit) {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) onNoisy()
        }
    }

    init {
        // The system sends it: exported, it is heard on every Android version; another app
        // could at most pause the film.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_EXPORTED)
    }

    fun stop() = context.unregisterReceiver(receiver)
}

/**
 * The player as the phone sees it (#235): the audio focus, the headphones, and a [MediaSession]
 * (Android's own) that says what plays to the lock screen, the notification shade and the
 * headset, with a notification that carries it. Each of them only calls [controls]. Made when the
 * player opens, [release]d when it closes.
 */
class PlayerMedia(private val context: Context, private val controls: MediaControls) {
    private val focus = AudioFocus(context, controls::onFocusChange)
    private val noisy = Noisy(context, controls::onNoisy)
    private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** The notification's and the small window's buttons, sent as broadcasts of the app alone. */
    private val buttons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            intent.action?.let(controls::onAction)
        }
    }

    private val session = MediaSession(context, "Bobine").apply {
        setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() = controls.play()

                override fun onPause() = controls.pause()

                override fun onStop() = controls.pause()

                override fun onFastForward() = controls.skipBy(MEDIA_SKIP_SECONDS)

                override fun onRewind() = controls.skipBy(-MEDIA_SKIP_SECONDS)

                override fun onCustomAction(action: String, extras: android.os.Bundle?) = controls.onAction(action)

                // The keys as they come, so the headset's single button and next and previous
                // do what the player does, whatever the session's own defaults.
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val key = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                    if (key.action != KeyEvent.ACTION_DOWN) return controls.handles(key.keyCode)
                    if (key.repeatCount > 0) return true
                    return controls.onKey(key.keyCode)
                }
            },
            Handler(Looper.getMainLooper()),
        )
        setSessionActivity(openApp())
        isActive = true
    }

    private var shown: Pair<NowPlaying, Bitmap?>? = null

    init {
        ContextCompat.registerReceiver(
            context,
            buttons,
            IntentFilter().apply { listOf(REWIND, PLAY_PAUSE, FORWARD).forEach(::addAction) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Playing", NotificationManager.IMPORTANCE_LOW).apply {
                description = "The film playing, its play, pause and skips"
                setShowBadge(false)
            },
        )
    }

    /** The film is to play: it takes the focus, and does not play over a call that keeps it. */
    fun takeFocus() {
        if (!focus.take()) controls.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    }

    /** The system is told what plays now; the notification follows when what it shows changed. */
    fun show(now: NowPlaying, poster: Bitmap?) {
        session.setPlaybackState(playbackStateOf(now, SystemClock.elapsedRealtime()))
        val last = shown
        val changed = last == null || last.second !== poster || last.first.copy(position = 0.0) != now.copy(position = 0.0)
        if (!changed) return
        shown = now to poster
        session.setMetadata(metadataOf(now, poster))
        notifications.notify(NOTIFICATION, notification(now, poster))
    }

    /** −10 s, play or pause, +10 s: the small window's buttons. */
    fun smallWindowActions(playing: Boolean): List<RemoteAction> = listOf(
        RemoteAction(Icon.createWithResource(context, R.drawable.media_rewind), "−10", "Back 10 seconds", button(REWIND)),
        if (playing) {
            RemoteAction(Icon.createWithResource(context, R.drawable.media_pause), "Pause", "Pause", button(PLAY_PAUSE))
        } else {
            RemoteAction(Icon.createWithResource(context, R.drawable.media_play), "Play", "Play", button(PLAY_PAUSE))
        },
        RemoteAction(Icon.createWithResource(context, R.drawable.media_forward), "+10", "Forward 10 seconds", button(FORWARD)),
    )

    /** The player closes: the focus goes back, the session and its notification go away. */
    fun release() {
        notifications.cancel(NOTIFICATION)
        session.isActive = false
        session.release()
        runCatching { context.unregisterReceiver(buttons) }
        runCatching { noisy.stop() }
        focus.abandon()
    }

    private fun notification(now: NowPlaying, poster: Bitmap?): Notification {
        val action = { icon: Int, title: String, what: String -> Notification.Action.Builder(Icon.createWithResource(context, icon), title, button(what)).build() }
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.mark)
            .setContentTitle(now.title)
            .setContentText(now.line)
            .setLargeIcon(poster)
            .setContentIntent(openApp())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(now.playing)
            .setOnlyAlertOnce(true)
            .addAction(action(R.drawable.media_rewind, "Back 10 seconds", REWIND))
            .addAction(if (now.playing) action(R.drawable.media_pause, "Pause", PLAY_PAUSE) else action(R.drawable.media_play, "Play", PLAY_PAUSE))
            .addAction(action(R.drawable.media_forward, "Forward 10 seconds", FORWARD))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun button(what: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        what.hashCode(),
        Intent(what).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The app brought back as it was, the player on it, as the launcher's icon does. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent(context, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val CHANNEL = "playing"
        const val NOTIFICATION = 235
    }
}
