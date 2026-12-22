package org.bobine.app

import android.app.RemoteAction
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer

/** Whether leaving the app keeps the film in the small window: not yet. */
fun keepsInSmallWindow(state: PlayerState, failed: Boolean): Boolean = false

/** The small floating window: it opens, but closing it does nothing yet. */
class SmallWindow(
    private val activity: ComponentActivity,
    private val actions: (playing: Boolean) -> List<RemoteAction>,
    private val onClosed: () -> Unit,
) {
    var shown by mutableStateOf(false)
        private set

    private val modeChanged = Consumer<PictureInPictureModeChangedInfo> { shown = it.isInPictureInPictureMode }

    fun start() = activity.addOnPictureInPictureModeChangedListener(modeChanged)

    fun stop() = activity.removeOnPictureInPictureModeChangedListener(modeChanged)
}
