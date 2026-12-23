package org.bobine.app

import android.os.SystemClock
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A film watched once and started again (#286), in the real app over the real Rust core: the
 * server lists it watched and in progress, the browsing test's invented titles otherwise. A
 * screenshot of the Home, of its poster's sheet and of its page.
 */
class WatchedAgainOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun a_watched_film_started_again_is_in_continue_watching_and_its_page_offers_resume() {
        FakeServer(ROUTES + WATCHED_AGAIN, token = TOKEN).use { server ->
            rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            assertTrue("the Home never showed", waitFor("Next up"))
            // The Harbour is all Continue watching holds: the row is there only with it.
            assertTrue("the watched film started again is missing from Continue watching", waitFor("Continue watching"))
            SystemClock.sleep(600)
            screenshot("home")

            rule.onAllNodes(hasText("The Quiet Harbour")).onFirst().performTouchInput { longClick() }
            assertTrue("a long press on its poster opened no sheet", waitForTag("actions"))
            assertTrue("its poster's sheet does not offer Resume", shown("Resume"))
            assertTrue("its poster's sheet does not say it is watched", shown("Mark as unwatched"))
            SystemClock.sleep(600)
            screenshot("poster-sheet")

            rule.onAllNodes(hasText("Open")).onFirst().performClick()
            assertTrue("the film's page never showed", waitFor("4K HDR10") && waitForTag("watched"))
            rule.onNodeWithTag("watched").assertIsOn()
            assertTrue("its page does not offer Resume", shown("Resume"))
            // The time left says how far, above Play (#283).
            assertTrue("its page does not say how far the viewer went", shown("1h 30m left"))
            SystemClock.sleep(600)
            screenshot("film")
        }
    }

    private companion object {
        /** The Harbour watched once and started again: the server's watched mark and its position. */
        val WATCHED_AGAIN: Map<String, Any> = mapOf(
            "/UserItems/Resume" to items(film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"PlaybackPositionTicks":12000000000,"Played":true}""")),
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replace("\"Played\":false", "\"Played\":true"),
        )
    }
}
