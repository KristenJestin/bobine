package org.bobine.app

import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.hasTestTag
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
