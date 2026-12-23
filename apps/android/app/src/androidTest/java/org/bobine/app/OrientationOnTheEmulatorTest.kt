package org.bobine.app

import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.ui.test.hasTestTag
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The app follows the phone, portrait or landscape; only the player turns to landscape while a
 * film plays, and gives the orientation back when it closes (#200).
 */
class OrientationOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** The phone turns freely again for the next test. */
    @After
    fun unfreeze() {
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private fun portrait(): Boolean {
        var portrait = false
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            portrait = rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                view.height > view.width
        }
        return portrait
    }

    @Test
    fun the_sign_in_follows_the_phone_in_portrait() {
        automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        runCatching { rule.waitUntil(10_000) { portrait() } }
        runCatching {
            rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
        }
        screenshot("portrait")
        assertTrue("the app stays in landscape with the phone upright", portrait())
        assertTrue("the sign-in is not on the screen", rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun the_player_turns_to_landscape_and_back() {
        openFilm("film-4x3-h264.mkv")
        settle()
        screenshot("playing")
        assertEquals(
            "the player does not ask for landscape",
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            rule.activity.requestedOrientation,
        )
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        screenshot("closed")
        assertEquals(
            "the orientation is not given back once the player closes",
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            rule.activity.requestedOrientation,
        )
    }

    /**
     * Opened with the phone upright, a film shows first at its own ratio: never a picture mpv drew
     * for the upright screen, stretched by the system over the screen lying down (#253). Each
     * opening is captured at the moment the cover has left.
     */
    @Test
    fun a_film_opened_upright_never_shows_a_picture_drawn_for_another_size() {
        automation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        val wrong = mutableListOf<String>()
        for (opening in 1..OPENINGS) {
            waitFor("opening $opening: the phone is not upright before the film opens", 10_000) { portrait() }
            openFilm(FILM_4X3)
            // openFilm waits for the app to be idle, which the cover may already have left: a local
            // film opens fast. The screen is taken as soon as it has.
            waitFor("opening $opening: the film's cover never left", 60_000) { !tagged("player-loading") }
            // The first screen with the film on it: black or the cover may still show while the
            // screen turns (the tree is read between two frames), a stretched picture never.
            val until = SystemClock.uptimeMillis() + 10_000
            var shot = automation.takeScreenshot() ?: error("no screenshot of opening $opening")
            while (filmGround(shot) == null && SystemClock.uptimeMillis() < until) {
                SystemClock.sleep(100)
                shot = automation.takeScreenshot() ?: shot
            }
            save(shot, "opening-$opening")
            val ground = filmGround(shot)
            val ratio = ground?.let { it.width().toDouble() / it.height() }
            if (ratio == null || abs(ratio - 4.0 / 3) > 4.0 / 3 * RATIO_TOLERANCE) {
                wrong += "opening $opening: ${filmGroundSays(shot)}, not the film's 1.33: stretched"
            }
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            waitFor("opening $opening: the player did not close", 10_000) {
                rule.activity.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        assertTrue("${wrong.size} of $OPENINGS openings showed a picture drawn for another size:\n${wrong.joinToString("\n")}", wrong.isEmpty())
    }

    companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"

        /** How many times the film opens from upright. */
        const val OPENINGS = 5

        /** How far from the film's ratio its picture may be, the white frame and rounding counted. */
        const val RATIO_TOLERANCE = 0.08
    }
}
