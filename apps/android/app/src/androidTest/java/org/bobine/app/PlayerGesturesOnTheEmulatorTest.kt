package org.bobine.app

import android.os.SystemClock
import android.view.WindowManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's controls in the hand, over a local film on the emulator (#205): a double tap seeks,
 * the controls stay while the film is paused or a panel is open, and a drag on the left half
 * changes the screen's brightness, which comes back once the player closes.
 *
 * The film is `film-4x3-h264.mkv` of `emulator.sh`: 20 seconds, a yellow subtitle from the start.
 */
class PlayerGesturesOnTheEmulatorTest : EmulatorTest() {
    @Test
    fun a_double_tap_on_the_right_seeks_ten_seconds_forward() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        // From the start: on a slow emulator the pause comes late in the film, and a skip stops a
        // second before its end, so ten seconds forward could not be reached from there.
        while (elapsed() > 0) {
            val at = elapsed()
            rule.onNode(hasContentDescription("Back 10 seconds")).performClick()
            waitFor("Back 10 seconds did not move back from ${clock(at.toDouble())}", 10_000) { elapsed() < at }
        }
        val before = elapsed()
        hideControls()
        rule.onRoot().performTouchInput { doubleClick(Offset(width * 0.8f, height * 0.5f)) }
        screenshot("double-tap")
        showControls()
        waitFor("a double tap on the right did not seek ten seconds forward from ${clock(before.toDouble())}", 10_000) {
            elapsed() >= before + 9
        }
        screenshot("after")
    }

    @Test
    fun the_controls_stay_while_paused() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        // Longer than the controls stay while the film plays.
        SystemClock.sleep(5_000)
        screenshot("paused")
        assertTrue("the controls hid while the film was paused", controlsShown())
    }

    @Test
    fun the_controls_stay_while_a_panel_is_open() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        openTracks()
        // The film plays on, longer than the controls stay while it plays.
        SystemClock.sleep(5_000)
        screenshot("panel")
        assertTrue("the audio and subtitles panel closed by itself", tagged("tracks-panel"))
        assertTrue("the controls hid while a panel was open", controlsShown())

        closePanels()
        openSettings()
        SystemClock.sleep(5_000)
        screenshot("settings")
        assertTrue("the settings closed by themselves", tagged("settings-sheet"))
        assertTrue("the controls hid while the settings were open", controlsShown())
    }

    @Test
    fun the_brightness_comes_back_when_the_player_closes() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        hideControls()
        assertEquals("the player changed the brightness by itself", WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE, brightness(), 0f)
        rule.onRoot().performTouchInput {
            swipe(Offset(width * 0.25f, height * 0.75f), Offset(width * 0.25f, height * 0.35f), durationMillis = 600)
        }
        screenshot("brighter")
        waitFor("a drag up on the left half did not change the brightness", 5_000) {
            brightness() != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }

        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        waitFor("the phone's own brightness did not come back when the player closed", 5_000) {
            brightness() == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /** The window's brightness: `BRIGHTNESS_OVERRIDE_NONE` while the phone's own applies. */
    private fun brightness(): Float {
        var level = 0f
        rule.runOnUiThread { level = rule.activity.window.attributes.screenBrightness }
        return level
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
    }
}
