package org.bobine.app

import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.view.KeyEvent

/** What the headset's keys, the lock screen and the small window skip, in seconds. */
const val MEDIA_SKIP_SECONDS = 10.0

/**
 * What the world around the film does to it (#235): another app's sound, a call or an alarm (the
 * audio focus), headphones unplugged, the headset's and the lock screen's keys. Over [Playback];
 * the Android side ([PlayerMedia]) only hands it what happens. mpv plays the sound itself: the
 * focus only pauses it.
 */
class MediaControls(private val playback: Playback) {
    /** Paused for a moment's loss of the focus: it plays again when the focus comes back. */
    private var pausedForAMoment = false

    /** A change of the audio focus, as `AudioManager.OnAudioFocusChangeListener` hands it. */
    fun onFocusChange(change: Int) {
        when (change) {
            // Another app plays for good: the film waits for the viewer.
            AudioManager.AUDIOFOCUS_LOSS -> pause()
            // A call, an alarm: it goes on by itself after, unless it was paused already.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (!playback.state.value.paused) {
                playback.pause()
                pausedForAMoment = true
            }
            AudioManager.AUDIOFOCUS_GAIN -> if (pausedForAMoment) play()
            // A notification's sound: the system lowers the film's meanwhile.
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Unit
        }
    }

    /** The sound would go to the speaker: headphones unplugged, a Bluetooth headset gone. */
    fun onNoisy() = pause()

    /**
     * mpv says the film plays or is paused. Played meanwhile, by the viewer, the film paused for a
     * call is theirs again: a pause they make after it stays when the call ends.
     */
    fun onPaused(paused: Boolean) {
        if (!paused) pausedForAMoment = false
    }

    fun play() {
        pausedForAMoment = false
        playback.play()
    }

    fun pause() {
        pausedForAMoment = false
        playback.pause()
    }

    fun togglePause() = if (playback.state.value.paused) play() else pause()

    fun skipBy(seconds: Double) = playback.skipBy(seconds)

    /** One of the session's custom actions, [REWIND] or [FORWARD]. */
    fun onAction(action: String) {
        when (action) {
            REWIND -> skipBy(-MEDIA_SKIP_SECONDS)
            FORWARD -> skipBy(MEDIA_SKIP_SECONDS)
            PLAY_PAUSE -> togglePause()
        }
    }

    /**
     * A key of the headset, of a Bluetooth device or of the system's media controls, pressed down:
     * whether it was one of the player's. The headset's single button plays and pauses; next and
     * previous skip, as the player's −10 and +10 do.
     */
    fun onKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> togglePause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> play()
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> pause()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_NEXT -> skipBy(MEDIA_SKIP_SECONDS)
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> skipBy(-MEDIA_SKIP_SECONDS)
            else -> return false
        }
        return true
    }

    /** Whether [keyCode] is one of the player's keys ([onKey]): its release is taken too. */
    fun handles(keyCode: Int) = keyCode in KEYS

    private companion object {
        val KEYS = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )
    }
}

/**
 * What the system is told plays: the title, its line, where the film is and how long it lasts.
 * Never an address: the title of a picked file is its name, a film of the server's its heading.
 */
data class NowPlaying(
    val title: String,
    val line: String?,
    val duration: Double,
    val position: Double,
    val playing: Boolean,
    val speed: Double,
)

fun nowPlaying(title: String, line: String?, state: PlayerState) = NowPlaying(
    title = title,
    line = line?.takeIf { it.isNotEmpty() },
    duration = state.duration,
    position = state.position,
    playing = !state.paused && !state.ended,
    speed = state.speed,
)

/** The session's metadata: [poster] is the picture's pixels, never where it came from. */
fun metadataOf(now: NowPlaying, poster: Bitmap?): MediaMetadata = MediaMetadata.Builder().apply {
    putString(MediaMetadata.METADATA_KEY_TITLE, now.title)
    putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, now.title)
    now.line?.let {
        putString(MediaMetadata.METADATA_KEY_ARTIST, it)
        putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, it)
    }
    if (now.duration > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, (now.duration * 1000).toLong())
    poster?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) }
}.build()

/** What the keys and the lock screen can do to the film. */
const val MEDIA_ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
    PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_STOP

/** The custom actions of the session: −10 s and +10 s, which the lock screen shows beside play. */
const val REWIND = "org.bobine.app.media.REWIND"
const val FORWARD = "org.bobine.app.media.FORWARD"

/** The small window's and the notification's play or pause. */
const val PLAY_PAUSE = "org.bobine.app.media.PLAY_PAUSE"

/**
 * The session's state: playing or paused, where the film is, and how fast it goes. No previous
 * nor next: the lock screen shows −10 s and +10 s in their place.
 */
fun playbackStateOf(now: NowPlaying, at: Long): PlaybackState = PlaybackState.Builder()
    .setActions(MEDIA_ACTIONS)
    .addCustomAction(PlaybackState.CustomAction.Builder(REWIND, "Back 10 seconds", R.drawable.media_rewind).build())
    .addCustomAction(PlaybackState.CustomAction.Builder(FORWARD, "Forward 10 seconds", R.drawable.media_forward).build())
    .setState(
        if (now.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
        (now.position * 1000).toLong(),
        if (now.playing) now.speed.toFloat() else 0f,
        at,
    )
    .build()
