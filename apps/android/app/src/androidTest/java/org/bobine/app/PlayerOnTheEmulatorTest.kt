package org.bobine.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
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

        showControls()
        rule.onNodeWithText("Stats").performClick()
        settle()
        screenshot("stats")
    }

    @Test
    fun switching_subtitle_tracks_shows_the_new_one() {
        openFilm(FILM_4X3)
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        hideControls()
        settle()
        assertSubtitleInside(screenshot("plain"), SubtitleInk.Yellow, "Plain")

        showControls()
        rule.onNodeWithText("Subtitles").performClick()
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

        showControls()
        rule.onNodeWithText("Subtitles").performClick()
        // The menu ticks the track mpv says is selected.
        rule.onNode(hasText("Styled", substring = true) and hasText("✓", substring = true)).assertExists()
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

        showControls()
        rule.onNodeWithText("Stats").performClick()
        settle()
        screenshot("stats")
    }

    /** The play button, in the middle of the controls: the picture stays still for the screenshots. */
    private fun pause() {
        showControls()
        rule.onRoot().performTouchInput { click(center) }
        rule.waitForIdle()
    }

    /** The fit mode's button shows the mode in use; a press moves to the next one. */
    private fun nextFitMode(current: String, next: String) {
        showControls()
        rule.onNodeWithText(current).performClick()
        rule.onNodeWithText(next).assertExists()
        hideControls()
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
