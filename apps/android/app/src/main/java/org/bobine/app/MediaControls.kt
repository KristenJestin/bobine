package org.bobine.app

import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.PlaybackState

/** The custom actions of the session: −10 s and +10 s, which the lock screen shows beside play. */
const val REWIND = "org.bobine.app.media.REWIND"
const val FORWARD = "org.bobine.app.media.FORWARD"

/** What the world around the film does to it (#235): not yet. */
class MediaControls(private val playback: Playback) {
    fun onFocusChange(change: Int) = Unit

    fun onNoisy() = Unit

    fun onPaused(paused: Boolean) = Unit

    fun play() = Unit

    fun pause() = Unit

    fun onAction(action: String) = Unit

    fun onKey(keyCode: Int): Boolean = false
}

data class NowPlaying(
    val title: String,
    val line: String?,
    val duration: Double,
    val position: Double,
    val playing: Boolean,
    val speed: Double,
)

fun nowPlaying(title: String, line: String?, state: PlayerState) =
    NowPlaying(title, line, state.duration, state.position, !state.paused, state.speed)

fun metadataOf(now: NowPlaying, poster: Bitmap?): MediaMetadata = MediaMetadata.Builder().build()

fun playbackStateOf(now: NowPlaying, at: Long): PlaybackState = PlaybackState.Builder().build()
