package org.bobine.app

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A change of the phone's settings while a film plays (its font size, its language) leaves the
 * film playing: the activity is not made again, which would close the player (#206).
 */
class ConfigurationOnTheEmulatorTest : EmulatorTest() {
    /** Runs [command] as the shell, to its end. */
    private fun shell(command: String) {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    /** The next test has the phone's own font size. */
    @After
    fun normalFontSize() = shell("settings put system font_scale 1.0")

    @Test
    fun the_film_goes_on_after_a_font_size_change() {
        openFilm("film-4x3-h264.mkv")
        waitForSubtitle(SubtitleInk.Yellow, "playing")
        val playing = rule.activity
        shell("settings put system font_scale 1.3")
        waitFor("the phone's font size did not change", 10_000) { rule.activity.resources.configuration.fontScale > 1.2f }
        settle()
        screenshot("larger-font")
        assertTrue("the activity was made again: the film closed", rule.activity === playing)
        runCatching { showControls() }
        assertTrue("the player closed with the font size change", controlsShown())
    }
}
