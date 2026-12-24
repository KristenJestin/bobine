package org.bobine.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The update's strip (#343): its words for each state, its mark, and the room it takes on the Home. */
class UpdateStripTest {
    private val version = AppVersion.parse("0.3.0-beta.96")!!
    private val release = Release(version, Asset("https://github.com/invented/bobine-0.3.0-beta.96.apk", 1))

    /** The title, the line, the button and whether the cross shows, at [progress]. */
    private fun said(state: UpdateState, progress: Float = 0f) =
        listOf(updateTitle(state), updateLine(state, progress)?.first, updateAction(state), dismissable(state))

    @Test
    fun a_version_is_written_with_spaces() {
        assertEquals("0.3.0 beta 96", shown(version))
        assertEquals("0.3.0", shown(AppVersion.parse("0.3.0")!!))
    }

    @Test
    fun a_new_version_is_offered_in_its_words() {
        assertEquals(listOf("New version", "0.3.0 beta 96", "Update", true), said(UpdateState.Offered(release)))
        assertEquals(listOf("New version", "Android asks once to allow it", "Allow", true), said(UpdateState.Permission(release)))
    }

    @Test
    fun downloading_says_its_percent_and_nothing_to_press() {
        assertEquals(listOf("Downloading", "43%", null, false), said(UpdateState.Downloading(release), 0.43f))
    }

    @Test
    fun a_film_playing_as_the_download_ends_waits_for_it() {
        assertEquals(listOf("Ready to install", "Once the film is closed", null, false), said(UpdateState.Waiting(release)))
    }

    @Test
    fun installing_says_what_android_does() {
        assertEquals(listOf("Installing", "Bobine closes to update", null, false), said(UpdateState.Installing(release, quiet = true)))
        assertEquals(listOf("Installing", "Android asks you to confirm", null, false), said(UpdateState.Installing(release)))
        assertEquals(listOf("Installing", "Android asks you to confirm", "Continue", false), said(UpdateState.Installing(release, asks = true, quiet = true)))
    }

    @Test
    fun a_download_cut_or_refused_says_why_in_a_few_words() {
        assertEquals(listOf("Download cut", DOWNLOAD_CUT, "Try again", true), said(UpdateState.Failed(release, DOWNLOAD_CUT)))
        assertEquals(listOf("Not installed", NOT_INSTALLED, "Try again", true), said(UpdateState.Failed(release, NOT_INSTALLED)))
        assertEquals(listOf("Not installed", NOT_BOBINE, null, true), said(UpdateState.Refused(release, NOT_BOBINE)))
        // A few words: no sentence of the strip's runs on, nor ends on a period.
        listOf(DOWNLOAD_CUT, NOT_INSTALLED, NOT_BOBINE, NOT_NEWER, GONE, WINDOW_UNOPENED, ASKS_TO_CONFIRM, CLOSES_TO_UPDATE, WAITS_FOR_THE_FILM)
            .forEach { assertTrue("too long, or a sentence: $it", it.length <= 36 && !it.endsWith(".")) }
    }

    @Test
    fun the_settings_keep_their_own_states() {
        assertEquals("0.3.0 beta 96", updateLine(UpdateState.UpToDate(version), 0f)?.first)
        assertNull(updateAction(UpdateState.Checking))
        assertFalse("nothing to hide while it looks", dismissable(UpdateState.Checking))
        assertEquals("Try again", updateAction(UpdateState.CheckFailed(GITHUB_UNREACHABLE)))
        listOf(UpdateState.Hidden, UpdateState.Checking, UpdateState.UpToDate(version), UpdateState.CheckFailed(GITHUB_UNREACHABLE))
            .forEach { assertFalse("$it floats on the Home", onHome(it)) }
        listOf(
            UpdateState.Offered(release), UpdateState.Permission(release), UpdateState.Downloading(release), UpdateState.Waiting(release),
            UpdateState.Installing(release), UpdateState.Failed(release, DOWNLOAD_CUT), UpdateState.Refused(release, GONE),
        ).forEach { assertTrue("$it is not on the Home", onHome(it)) }
    }

    @Test
    fun the_mark_is_the_progress() {
        assertEquals("offered, the mark as it is", ReelPose(), stripPose(UpdateState.Offered(release), 0f, 1f))
        assertEquals(ReelPose(sweep = 0f), stripPose(UpdateState.Downloading(release), 0f, null))
        assertEquals(154.8f, stripPose(UpdateState.Downloading(release), 0.43f, null).sweep, 0.001f)
        assertEquals("downloading, the holes notch", progressPose(2f, 0.43f), stripPose(UpdateState.Downloading(release), 0.43f, 2f))
        assertEquals("waiting for the film, whole and still", ReelPose(sweep = 360f), stripPose(UpdateState.Waiting(release), 1f, 2f))
        assertEquals("installing, the arc winds", waitingPose(2f), stripPose(UpdateState.Installing(release), 1f, 2f))
        assertEquals("cut, where it stopped", 223.2f, stripPose(UpdateState.Failed(release, DOWNLOAD_CUT), 0.62f, 2f).sweep, 0.001f)
    }

    @Test
    fun the_mark_moves_while_it_downloads_and_installs_unless_the_animations_are_off() {
        assertTrue(moves(UpdateState.Installing(release), animations = true))
        assertTrue(moves(UpdateState.Downloading(release), animations = true))
        assertFalse("animations off", moves(UpdateState.Installing(release), animations = false))
        assertFalse("animations off", moves(UpdateState.Downloading(release), animations = false))
        assertFalse("waiting", moves(UpdateState.Waiting(release), animations = true))
        assertFalse("offered", moves(UpdateState.Offered(release), animations = true))
        assertEquals("installing with the animations off: the plain mark", ReelPose(), stripPose(UpdateState.Installing(release), 1f, null))
    }

    @Test
    fun the_home_gives_the_strip_room_only_while_it_shows() {
        assertEquals("its height and its gap above the bar", 74.dp, updateRoom(shown = true, height = 64.dp))
        assertEquals(0.dp, updateRoom(shown = false, height = 64.dp))
    }
}
