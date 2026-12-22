package org.bobine.app

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A local film on the emulator, with the real libmpv (decoding in software there): its subtitles
 * whole and inside the screen in every fit mode, and the subtitle tracks switched from the menu.
 *
 * The films (`emulator.sh`): `film-4x3-h264.mkv`, a 4:3 picture that Fill crops hard at the top and
 * the bottom, with a plain SRT in yellow (`Plain`, shown first) and a styled, positioned ASS
 * in magenta (`Styled`); `film-cinema-hevc.mkv`, a 2.4:1 picture in HEVC with the same SRT.
 */
class PlayerOnTheEmulatorTest : EmulatorTest() {
    @Test
    fun a_local_file_plays_with_its_subtitles_inside_the_screen_in_every_fit_mode() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        hideControls()
        settle()
        val fit = assertSubtitleInside(screenshot("fit"), SubtitleInk.Yellow, "Fit")

        nextFitMode("Fit", "Fill")
        assertSubtitleInside(screenshot("fill"), SubtitleInk.Yellow, "Fill", fit)
        nextFitMode("Fill", "Stretch")
        assertSubtitleInside(screenshot("stretch"), SubtitleInk.Yellow, "Stretch", fit)
        nextFitMode("Stretch", "Fit")
        zoomIn()
        assertSubtitleInside(screenshot("fit-zoomed"), SubtitleInk.Yellow, "Fit zoomed in", fit)
        nextFitMode("Fit", "Fill")
        zoomIn()
        assertSubtitleInside(screenshot("fill-zoomed"), SubtitleInk.Yellow, "Fill zoomed in", fit)

        showStats()
        screenshot("stats")
    }

    @Test
    fun switching_subtitle_tracks_shows_the_new_one() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        hideControls()
        settle()
        assertSubtitleInside(screenshot("plain"), SubtitleInk.Yellow, "Plain")

        openTracks()
        rule.onNodeWithText("Styled", substring = true).assertExists()
        screenshot("menu")
        rule.onNodeWithText("Styled", substring = true).performClick()
        rule.waitForIdle()
        hideControls()
        val styled = waitForSubtitle(SubtitleInk.Magenta, "styled")
        assertSubtitleInside(styled, SubtitleInk.Magenta, "Styled")
        assertTrue(
            "the plain subtitle is still on the screen after switching to the styled one",
            inked(styled, SubtitleInk.Yellow).pixels < MIN_INK,
        )

        openTracks()
        // The panel ticks the track mpv says is selected.
        rule.onNode(hasText("Styled", substring = true) and isSelected()).assertExists()
        screenshot("menu-after")
    }

    @Test
    fun an_hevc_file_plays_with_its_subtitles_inside_the_screen() {
        openFilm(FILM_CINEMA)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        hideControls()
        settle()
        val fit = assertSubtitleInside(screenshot("fit"), SubtitleInk.Yellow, "Fit")
        nextFitMode("Fit", "Fill")
        assertSubtitleInside(screenshot("fill"), SubtitleInk.Yellow, "Fill", fit)

        showStats()
        screenshot("stats")
    }

    @Test
    fun a_subtitle_stays_readable_while_the_controls_show() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        hideControls()
        settle()
        val hidden = screenshot("hidden")
        val fit = assertSubtitleInside(hidden, SubtitleInk.Yellow, "Fit, controls hidden")
        val place = inked(hidden, SubtitleInk.Yellow).box!!
        val grids = mutableListOf<String>()
        fun plain(shot: Bitmap, step: String) = shot.also {
            val lines = gridLines(it)
            Log.i("grid", "$step: $lines")
            if (lines > 3) grids += "$step ($lines)"
        }
        plain(hidden, "Fit")

        showControls()
        settle()
        assertAboveControls(plain(screenshot("fit-controls"), "Fit, controls shown"), "Fit", fit)

        hideControls()
        settle()
        val back = inked(plain(screenshot("hidden-again"), "Fit, controls hidden again"), SubtitleInk.Yellow).box!!
        assertTrue("the subtitle $back did not go back to its place $place when the controls hid", abs(back.bottom - place.bottom) <= 6)

        nextFitMode("Fit", "Fill")
        showControls()
        settle()
        assertAboveControls(plain(screenshot("fill-controls"), "Fill, controls shown"), "Fill", fit)
        zoomIn()
        showControls()
        settle()
        assertAboveControls(plain(screenshot("fill-zoomed-controls"), "Fill zoomed in, controls shown"), "Fill zoomed in", fit)
        // The picture's plain ground holds no line: whatever mpv draws, it draws whole.
        assertTrue("thin black lines over the picture: $grids", grids.isEmpty())
    }

    /**
     * For the review of #205, removed once read: whether thin black lines come with the moment the
     * film is paused at, the time it stays paused, or the fit mode. It says what it saw in the log
     * (`grid`) and asserts nothing.
     */
    @Test
    fun diagnostic_grid_against_the_moment_of_the_pause() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        fun see(step: String) {
            settle()
            val shot = screenshot(step)
            Log.i("grid", "diagnostic $step at ${if (controlsShown()) elapsed() else -1} s: ${gridLines(shot)}")
        }
        showControls()
        see("early-fit")
        SystemClock.sleep(14_000)
        nextFitMode("Fit", "Fill")
        showControls()
        see("early-fill-after-a-long-pause")
        val at = elapsed()
        rule.onNodeWithTag("play-pause").performClick()
        SystemClock.sleep((11 - at).coerceAtLeast(0) * 1_000L)
        showControls()
        rule.onNodeWithTag("play-pause").performClick()
        see("late-fill-paused")
        hideControls()
        see("late-fill-paused-hidden")
        openSettings()
        rule.onNodeWithText("Fit").performClick()
        closePanels()
        see("late-fit-paused")
        openSettings()
        rule.onNodeWithText("Fill").performClick()
        closePanels()
        showControls()
        rule.onNodeWithTag("play-pause").performClick()
        hideControls()
        see("late-fill-playing")
    }

    /** The subtitle is whole, inside the screen, and ends above the seek bar's area. */
    private fun assertAboveControls(shot: Bitmap, step: String, reference: Int) {
        assertSubtitleInside(shot, SubtitleInk.Yellow, "$step, controls shown", reference)
        val box = inked(shot, SubtitleInk.Yellow).box!!
        val top = controlsTop()
        assertTrue("$step: the subtitle $box reaches into the controls, which start at y=$top", box.bottom <= top)
    }

    /** Where the seek bar's area starts, in the screenshot's pixels (the window fills the screen). */
    private fun controlsTop(): Int =
        rule.onNodeWithTag("bottom-controls").fetchSemanticsNode().boundsInWindow.top.toInt()

    /** The settings sheet ticks the fit mode in use; a press on another one changes to it. */
    private fun nextFitMode(current: String, next: String) {
        openSettings()
        rule.onNode(hasText(current) and isSelected()).assertExists()
        rule.onNodeWithText(next).performClick()
        rule.onNode(hasText(next) and isSelected()).assertExists()
        hideControls()
        settle()
    }

    /** The statistics, the settings' last line, over the picture. */
    private fun showStats() {
        openSettings()
        rule.onNodeWithText("Statistics").performClick()
        closePanels()
        waitFor("the statistics did not show", 5_000) { tagged("stats") }
        settle()
    }

    /** A pinch that opens three times wider: the picture zoomed in, as far as the app lets it. */
    private fun zoomIn() {
        hideControls()
        rule.onRoot().performTouchInput {
            pinch(
                center - Offset(100f, 0f),
                center - Offset(300f, 0f),
                center + Offset(100f, 0f),
                center + Offset(300f, 0f),
            )
        }
        settle()
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
        const val FILM_CINEMA = "film-cinema-hevc.mkv"
    }
}
