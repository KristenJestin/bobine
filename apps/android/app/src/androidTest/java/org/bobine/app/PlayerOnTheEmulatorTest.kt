package org.bobine.app

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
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
        // A local file's track says its language's name, as a server's does.
        rule.onNodeWithText("French · Styled").assertExists()
        rule.onNodeWithText("Styled", substring = true).performClick()
        idle()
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

        showControls()
        settle()
        assertAboveControls(screenshot("fit-controls"), "Fit", fit)

        hideControls()
        settle()
        val back = inked(screenshot("hidden-again"), SubtitleInk.Yellow).box!!
        assertTrue("the subtitle $back did not go back to its place $place when the controls hid", abs(back.bottom - place.bottom) <= 6)

        nextFitMode("Fit", "Fill")
        showControls()
        settle()
        assertAboveControls(screenshot("fill-controls"), "Fill", fit)
        zoomIn()
        showControls()
        settle()
        assertAboveControls(screenshot("fill-zoomed-controls"), "Fill zoomed in", fit)
    }

    /**
     * #226: the picture was sometimes drawn under a black grid, for as long as the player lasted,
     * the weights of mpv's default scaler read from a table it uploads once. Every capture of a
     * playing film is checked for it ([gridLines]); here in Fit, Fill and zoomed in, then mpv, made
     * as the player makes it, scales with no such table.
     */
    @Test
    fun no_playback_is_drawn_under_a_grid() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        pause()
        hideControls()
        settle()
        screenshot("fit")
        nextFitMode("Fit", "Fill")
        screenshot("fill")
        zoomIn()
        hideControls()
        settle()
        screenshot("fill-zoomed")

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fonts = File(context.filesDir, "fonts.conf")
        val mpv = LibMpv(context, fonts)
        val scalers = try {
            listOf("scale", "cscale", "dscale").associateWith { mpv.getString(it) }
        } finally {
            mpv.destroy()
        }
        assertEquals(mapOf("scale" to "bilinear", "cscale" to "bilinear", "dscale" to "bilinear"), scalers)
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
        waitFor("$next is not ticked once pressed", 5_000) {
            rule.onAllNodes(hasText(next) and isSelected()).fetchSemanticsNodes().isNotEmpty()
        }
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
