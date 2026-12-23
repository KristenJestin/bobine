package org.bobine.app

import android.os.SystemClock
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A title's trailer (#245) in the real app, over the real Rust core, the real libmpv and a fake
 * server inside the test (the browsing test's invented titles): the server's own plays in the
 * app's player and the server is told nothing of it; one elsewhere is offered on its page; a
 * title without one shows no Trailer. A screenshot of each page.
 */
class TrailerOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never showed", waitUntil { shown("Continue watching") })
    }

    @Test
    fun a_trailer_on_the_server_plays_reports_nothing_and_back_returns_to_the_page() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val served = File(instrumentation.targetContext.cacheDir, "trailer.mkv")
        instrumentation.context.assets.open("film-4x3-h264.mkv").use { from -> served.outputStream().use { from.copyTo(it) } }
        val routes = ROUTES + mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replaceFirst("\"Type\":\"Movie\"", "\"Type\":\"Movie\",\"LocalTrailerCount\":1"),
            "/Items/$HARBOUR/LocalTrailers" to
                """[{"Id":"$TRAILER","Name":"Trailer","Type":"Trailer","MediaSources":[{"Id":"$TRAILER_SOURCE","Container":"mkv"}]}]""",
        )
        FakeServer(routes, files = mapOf("/Videos/$TRAILER/stream" to served), token = TOKEN).use { server ->
            signIn(server)
            tap("The Quiet Harbour")
            assertTrue("the film's page shows no Trailer", waitUntil { shown("4K HDR10") && tagged("trailer") })
            SystemClock.sleep(600)
            screenshot("film-trailer")

            rule.onNodeWithTag("trailer").performScrollTo().performClick()
            waitFor("the trailer was not streamed", 30_000) { server.streamed.isNotEmpty() }
            assertFalse("a trailer offered to resume", shown("Resume at"))
            showControls()
            waitFor("the trailer does not play", 30_000) { runCatching { elapsed() >= 2 }.getOrDefault(false) }
            screenshot("trailer-playing")
            // Long enough for the reports a film would send by now.
            SystemClock.sleep(2_000)
            back()
            assertTrue("Back did not return to the film's page", waitUntil { shown("4K HDR10") && tagged("trailer") })
            SystemClock.sleep(1_000)

            assertTrue("the server was told of the trailer: ${server.reports.map { it.first }}", server.reports.isEmpty())
            assertFalse("the trailer opened a playback session", server.requests.any { it.contains("/PlaybackInfo") })
            assertTrue("a request for the trailer came without the token in its header", server.streamed.all { it })
            assertFalse("the token rides in an address", server.requests.any { it.contains(TOKEN) || it.contains("ApiKey", ignoreCase = true) })
        }
    }

    @Test
    fun a_trailer_elsewhere_is_offered_and_a_title_without_one_shows_none() {
        val routes = ROUTES + mapOf(
            "/Items/$TIDEWATER" to TIDEWATER_DETAIL.replaceFirst("\"People\":[]", "\"People\":[],\"RemoteTrailers\":[{\"Url\":\"$YOUTUBE\"}]"),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            tap("Tidewater")
            assertTrue("the series' page shows no Trailer", waitUntil { shown("A fishing town and its tides.") && tagged("trailer") })
            SystemClock.sleep(600)
            screenshot("series-trailer")
            back()

            // The film has none here.
            assertTrue("Back did not return to the Home", waitUntil { shown("Continue watching") })
            tap("The Quiet Harbour")
            assertTrue("the film's page never showed", waitUntil { shown("4K HDR10") && tagged("play") })
            assertFalse("a film without a trailer shows Trailer", tagged("trailer"))
            SystemClock.sleep(600)
            screenshot("film-without-trailer")
        }
    }

    companion object {
        const val TRAILER = "7a000000000000000000000000000001"
        const val TRAILER_SOURCE = "7b000000000000000000000000000001"
        const val YOUTUBE = "https://www.youtube.com/watch?v=aBcDeFgHiJk"
    }
}
