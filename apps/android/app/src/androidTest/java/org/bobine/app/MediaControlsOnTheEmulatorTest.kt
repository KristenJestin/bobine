package org.bobine.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.abs

/**
 * The film and the phone around it (#235), with the real app and libmpv: leaving the app while
 * the film plays keeps it in the small window, paused it does not, and the system's media session
 * says what plays, never where from.
 */
class MediaControlsOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun leaving_the_app_while_a_film_plays_keeps_it_in_the_small_window() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        leaveWithTimeToPlay()
        // It plays on there: the session says so, before the twenty-second film ends.
        waitFor("the film does not play on in the small window", 5_000) { session().playbackState?.state == PlaybackState.STATE_PLAYING }
        settle()
        waitFor("the controls stay drawn in the small window", 5_000) { !drawn("player-back") && !drawn("play-pause") }
        assertSubtitleInsideTheSmallWindow()
        assertThePictureShowsTheFilmsRatio("small window")
        screenshot("small-window")
    }

    /**
     * A film that ended in the small window, then the small window made larger (a double tap on
     * it): mpv drew its last picture once as the size changed, into the buffer of the size before,
     * and nothing drew it again: the picture stayed shrunk in a corner (#349).
     */
    @Test
    fun a_film_ended_in_the_small_window_made_larger_shows_its_ratio() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        leaveWithTimeToPlay()
        waitFor("the twenty-second film did not end in the small window", 30_000) {
            session().playbackState?.state != PlaybackState.STATE_PLAYING
        }
        settle()
        val small = surfaceArea() ?: throw AssertionError("no SurfaceView in the small window")
        doubleTapOnTheScreen(small.exactCenterX(), small.exactCenterY())
        waitFor("a double tap on the small window did not make it larger than $small", 10_000) {
            (surfaceArea()?.width() ?: 0) > small.width()
        }
        settle()
        assertThePictureShowsTheFilmsRatio("larger small window")
        screenshot("ended-larger")
    }

    /** Two taps at [x], [y] of the screen, as fast as a finger's double tap: the small window is the system's. */
    private fun doubleTapOnTheScreen(x: Float, y: Float) {
        repeat(2) {
            val down = SystemClock.uptimeMillis()
            for ((action, at) in listOf(MotionEvent.ACTION_DOWN to down, MotionEvent.ACTION_UP to down + 40)) {
                val event = MotionEvent.obtain(down, at, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
                instrumentation.uiAutomation.injectInputEvent(event, true)
                event.recycle()
            }
            SystemClock.sleep(80)
        }
    }

    /**
     * The app left with Home, the film going into the small window. Back ten seconds first: the
     * twenty-second film still plays as the small window takes its size, which may come seconds
     * after the app is left.
     */
    private fun leaveWithTimeToPlay() {
        showControls()
        val at = elapsed()
        if (at > 10) {
            rule.onNode(hasContentDescription("Back 10 seconds")).performClick()
            waitFor("Back 10 seconds did not move back from $at s", 10_000) { elapsed() < at }
        }
        // On a slow emulator the film may have reached its end, where it stays paused.
        if (session().playbackState?.state != PlaybackState.STATE_PLAYING) session().transportControls.play()
        waitFor("the film does not play before the app is left", 5_000) { session().playbackState?.state == PlaybackState.STATE_PLAYING }
        home()
        waitFor("the film did not go into the small window when the app was left", 15_000) { inSmallWindow() }
    }

    @Test
    fun leaving_the_app_while_it_is_paused_does_not_open_the_small_window() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        home()
        SystemClock.sleep(3_000)
        assertFalse("a paused film went into the small window", inSmallWindow())
        screenshot("left")
    }

    @Test
    fun the_session_says_the_title_the_position_and_the_length_and_no_address() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        waitFor("the session does not say the film's length", 10_000) {
            (session().metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L) > 0L
        }
        val controller = session()
        val metadata = controller.metadata!!
        assertEquals(FILM_4X3, metadata.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertTrue("the session says no position", (controller.playbackState?.position ?: 0L) > 0L)
        val dump = shell("dumpsys media_session")
        assertTrue("the system does not know the session:\n$dump", FILM_4X3 in dump)
        for (address in listOf("fdclose", instrumentation.targetContext.cacheDir.path)) {
            assertFalse("the system's sessions hold an address ($address)", address in dump)
        }
        screenshot("playing")
    }

    /**
     * The film back from the small window to the full screen before the test ends, as a viewer
     * opening the app again brings it. A test ended with the app in the small window left
     * Android's own small window holding that task: the next test's film, left the same way,
     * stayed out of it now and then.
     */
    @After
    fun leaveTheSmallWindow() {
        if (!inSmallWindow()) return
        val activity = rule.activity
        activity.startActivity(Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        waitFor("the film did not come back from the small window", 10_000) { !inSmallWindow() }
    }

    /** The player's session, as the notification that carries it gives it to the system. */
    private fun session(): MediaController {
        val context = instrumentation.targetContext
        val shown = context.getSystemService(NotificationManager::class.java).activeNotifications
        val token = shown.firstNotNullOfOrNull {
            @Suppress("DEPRECATION")
            it.notification.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
        } ?: throw AssertionError("no notification carries the player's session")
        return MediaController(context, token)
    }

    /** The phone's Home button: the app is left as a viewer leaves it. */
    private fun home() {
        shell("input keyevent KEYCODE_HOME")
    }

    /**
     * Whether a node tagged [tag] is in the screen's composition. Read from the activity's own
     * root: the test rule sees only a resumed activity, and the small window's is paused.
     */
    private fun drawn(tag: String): Boolean {
        var found = false
        rule.runOnUiThread {
            val root = rootForTest(rule.activity.window.decorView) ?: error("no composition on the screen")
            found = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        }
        return found
    }

    private fun rootForTest(view: View): RootForTest? = when (view) {
        is RootForTest -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { rootForTest(view.getChildAt(it)) }
        else -> null
    }

    /**
     * The subtitle shows whole inside the small window's picture. Its ink is looked for there
     * alone: the launcher around it has yellow of its own.
     */
    private fun assertSubtitleInsideTheSmallWindow() {
        val until = SystemClock.uptimeMillis() + 30_000
        while (true) {
            rule.mainClock.advanceTimeByFrame()
            val shot = instrumentation.uiAutomation.takeScreenshot()
            val area = surfaceArea()
            if (shot != null && area != null && area.width() > 0 && area.height() > 0 &&
                area.left >= 0 && area.top >= 0 && area.right <= shot.width && area.bottom <= shot.height
            ) {
                val picture = Bitmap.createBitmap(shot, area.left, area.top, area.width(), area.height())
                val ink = inked(picture, SubtitleInk.Yellow)
                val box = ink.box
                if (ink.pixels >= SMALL_INK && box != null) {
                    assertTrue(
                        "the subtitle $box reaches the edge of the small window's picture ${area.width()}×${area.height()}: it is cut",
                        box.left > EDGE && box.top > EDGE && box.right < area.width() - EDGE && box.bottom < area.height() - EDGE,
                    )
                    return
                }
            }
            assertTrue("no subtitle in the small window in 30 s", SystemClock.uptimeMillis() < until)
            SystemClock.sleep(500)
        }
    }

    /**
     * The picture in the [where] is the film's, 4:3: not one drawn for another size and stretched
     * by the system (#253), nor a still picture drawn once into a buffer of the size before (#349).
     * The window's place and the screenshot are read one after the other while Android may still
     * move the window: a shot is judged only when the place is the same before and after it, and
     * the picture has 10 s to show its ratio. A wrong one still fails, with the whole screen kept,
     * and says whether the film was playing.
     */
    private fun assertThePictureShowsTheFilmsRatio(where: String) {
        val until = SystemClock.uptimeMillis() + 10_000
        var says = "no screenshot of the $where"
        while (true) {
            val before = surfaceArea()
            val shot = instrumentation.uiAutomation.takeScreenshot()
            val area = surfaceArea()
            if (shot != null && area != null && area == before && area.width() > 0 && area.height() > 0 &&
                area.left >= 0 && area.top >= 0 && area.right <= shot.width && area.bottom <= shot.height
            ) {
                val picture = Bitmap.createBitmap(shot, area.left, area.top, area.width(), area.height())
                val ground = filmGround(picture)
                val ratio = ground?.let { it.width().toDouble() / it.height() }
                if (ratio != null && abs(ratio - 4.0 / 3) <= 4.0 / 3 * 0.08) return
                says = "${filmGroundSays(picture)} in the picture at $area"
            } else if (area == null) {
                says = "no SurfaceView in the $where"
            }
            if (SystemClock.uptimeMillis() >= until) {
                instrumentation.uiAutomation.takeScreenshot()?.let { save(it, "${where.replace(' ', '-')}-failed") }
                if (session().playbackState?.state != PlaybackState.STATE_PLAYING) {
                    fail("the film does not play and the $where shows $says, not the film's 1.33: its still picture was not drawn again at the new size")
                }
                fail("the $where shows $says, not the film's 1.33: stretched")
            }
            SystemClock.sleep(500)
        }
    }

    /** Where the `SurfaceView` mpv draws into is on the screen. */
    private fun surfaceArea(): Rect? {
        var area: Rect? = null
        rule.runOnUiThread {
            val surface = surfaceView(rule.activity.window.decorView) ?: return@runOnUiThread
            val at = IntArray(2)
            surface.getLocationOnScreen(at)
            area = Rect(at[0], at[1], at[0] + surface.width, at[1] + surface.height)
        }
        return area
    }

    private fun surfaceView(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { surfaceView(view.getChildAt(it)) }
        else -> null
    }

    private fun inSmallWindow(): Boolean {
        var shown = false
        rule.runOnUiThread { shown = rule.activity.isInPictureInPictureMode }
        return shown
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"

        /** The small window's subtitle is small: fewer pixels of ink than full screen. */
        const val SMALL_INK = 40
    }
}
