package org.bobine.app

import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.pm.ActivityInfo
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle

/** Whether leaving the app keeps the film in the small window: only while it plays (#235). */
fun keepsInSmallWindow(state: PlayerState, failed: Boolean): Boolean =
    state.loaded && !state.paused && !state.ended && !failed

/**
 * The small floating window (picture in picture) of [activity] while a film plays in it: leaving
 * the app while the film plays keeps it there (`autoEnterEnabled` from Android 12, the leave hint
 * before), with [actions]' buttons. Closing the small window calls [onClosed], as Back does. Made
 * when the player opens, [stop]ped when it closes.
 */
class SmallWindow(
    private val activity: ComponentActivity,
    private val actions: (playing: Boolean) -> List<RemoteAction>,
    private val onClosed: () -> Unit,
) {
    /** The film is in the small window: the screen draws the picture alone. */
    var shown by mutableStateOf(false)
        private set

    private var keeps = false
    private var params: PictureInPictureParams? = null

    private val leaveHint = Runnable {
        // From Android 12 the system enters it itself, as the params say.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && keeps) params?.let { runCatching { activity.enterPictureInPictureMode(it) } }
    }

    private val modeChanged = Consumer<PictureInPictureModeChangedInfo> { info ->
        onModeChanged(info.isInPictureInPictureMode, activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    fun start() {
        activity.addOnUserLeaveHintListener(leaveHint)
        activity.addOnPictureInPictureModeChangedListener(modeChanged)
    }

    /** What leaving the app does now: [keepsIt] the film in the small window, of [width] by [height]. */
    fun update(keepsIt: Boolean, width: Long, height: Long) {
        keeps = keepsIt
        val built = PictureInPictureParams.Builder()
            .setActions(actions(keepsIt))
            .apply { ratio(width, height)?.let { setAspectRatio(it) } }
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(keepsIt).setSeamlessResizeEnabled(true) }
            .build()
        params = built
        // A phone whose maker turned the small window off says so by refusing them.
        runCatching { activity.setPictureInPictureParams(built) }
    }

    /**
     * The small window opened or closed. Closed while the activity no longer shows (it stopped
     * first), the viewer closed it: the film stops, as Back stops it. Opened from it, the window
     * grew back to full screen.
     */
    fun onModeChanged(inSmallWindow: Boolean, showing: Boolean) {
        val was = shown
        if (was == inSmallWindow) return
        shown = inSmallWindow
        // The launcher behind follows the phone, not the film's landscape; full screen, it turns again.
        activity.requestedOrientation =
            if (inSmallWindow) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (was && !inSmallWindow && !showing) onClosed()
    }

    /** The player closes: leaving the app no longer opens the small window. */
    fun stop() {
        activity.removeOnUserLeaveHintListener(leaveHint)
        activity.removeOnPictureInPictureModeChangedListener(modeChanged)
        keeps = false
        val off = PictureInPictureParams.Builder()
            .apply { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(false) }
            .build()
        runCatching { activity.setPictureInPictureParams(off) }
    }

    private companion object {
        /** The widest and the tallest the system takes: a film beyond them is drawn inside. */
        val WIDEST = Rational(239, 100)
        val TALLEST = Rational(100, 239)

        fun ratio(width: Long, height: Long): Rational? {
            if (width <= 0 || height <= 0) return null
            val ratio = Rational(width.toInt(), height.toInt())
            return when {
                ratio > WIDEST -> WIDEST
                ratio < TALLEST -> TALLEST
                else -> ratio
            }
        }
    }
}
