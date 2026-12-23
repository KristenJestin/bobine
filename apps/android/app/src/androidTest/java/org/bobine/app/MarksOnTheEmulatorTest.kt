package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_2
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Marking titles (#236) in the real app, over the real Rust core and a fake server inside the test
 * (the browsing test's invented titles): a film's page, a poster's and an episode's sheet, a
 * season, and the film's actions on a narrow phone with the largest font. A screenshot of each.
 */
class MarksOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun count(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun longPress(text: String) = rule.onAllNodes(hasText(text, substring = true)).onFirst().performTouchInput { longClick() }

    /** Whether the server was sent [line] (`POST /UserPlayedItems/<id>`), waiting for it. */
    private fun sent(server: FakeServer, line: String) = waitUntil { server.requests.toList().any { it.startsWith("$line?") || it.startsWith("$line ") } }

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    @Test
    fun a_film_marked_as_watched_and_put_in_my_list_shows_it_at_once() {
        FakeServer(ROUTES + MARKED, token = TOKEN).use { server ->
            signIn(server)
            tap("The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("4K HDR10") && waitForTag("my-list"))
            rule.onNodeWithTag("my-list").assertIsOff()
            rule.onNodeWithTag("watched").assertIsOff()
            SystemClock.sleep(600)
            screenshot("film-unmarked")
            assertTrue("the film's page does not say Favorite", shown("Favorite"))
            assertFalse("the film's page still says My list", shown("My list"))

            rule.onNodeWithTag("my-list").performScrollTo().performClick()
            rule.onNodeWithTag("watched").performScrollTo().performClick()
            rule.onNodeWithTag("my-list").assertIsOn()
            rule.onNodeWithTag("watched").assertIsOn()
            assertTrue("the server was not told of the favourite", sent(server, "POST /UserFavoriteItems/$HARBOUR"))
            assertTrue("the server was not told it was watched", sent(server, "POST /UserPlayedItems/$HARBOUR"))
            assertFalse("watched, the film still offers to resume", shown("Resume"))
            SystemClock.sleep(600)
            screenshot("film-marked")
        }
    }

    @Test
    fun a_long_press_on_a_poster_offers_the_actions_and_a_tap_still_opens_the_page() {
        FakeServer(ROUTES + MARKED, token = TOKEN).use { server ->
            signIn(server)
            longPress("The Quiet Harbour")
            assertTrue("a long press on a poster opened no sheet", waitForTag("actions"))
            listOf("Open", "Resume", "Add to Favorites", "Mark as watched").forEach { assertTrue("the poster's sheet has no $it", shown(it)) }
            SystemClock.sleep(600)
            screenshot("poster-sheet")
            tap("Open")
            assertTrue("Open did not open the film's page", waitFor("4K HDR10"))
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            assertTrue(waitFor("Continue watching"))

            // A tap still opens the page.
            tap("The Quiet Harbour")
            assertTrue("a tap on a poster no longer opens its page", waitFor("4K HDR10"))
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            assertTrue(waitFor("Continue watching"))

            // An episode of Continue watching, marked watched from its poster, leaves the row.
            // Its line in Continue watching: its place and what is left of it (#284).
            val episode = "S2 · E1 · 40m left"
            assertTrue("Continue watching has no Low Water", waitFor(episode))
            longPress(episode)
            assertTrue("a long press on an episode's poster opened no sheet", waitForTag("actions"))
            assertFalse("an episode's poster offers Favorites, which are its series'", shown("Add to Favorites"))
            SystemClock.sleep(600)
            screenshot("episode-poster-sheet")
            tap("Mark as watched")
            assertTrue("the episode did not leave Continue watching", waitUntil(5_000) { count(episode) == 0 })
            assertTrue("the server was not told", sent(server, "POST /UserPlayedItems/$LOW_WATER"))
            SystemClock.sleep(600)
            screenshot("left-continue-watching")
        }
    }

    @Test
    fun an_episode_and_a_season_are_marked_on_the_series_page() {
        FakeServer(ROUTES + MARKED, token = TOKEN).use { server ->
            signIn(server)
            tap("Tidewater")
            assertTrue("the series' page never showed", waitFor("Season 2"))
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasText("Bell Tower", substring = true)) }
            longPress("2. Bell Tower")
            assertTrue("a long press on an episode opened no sheet", waitForTag("actions"))
            assertTrue("the episode's sheet has no Play", shown("Play"))
            assertTrue("the episode's sheet has no Mark as watched", shown("Mark as watched"))
            SystemClock.sleep(600)
            screenshot("episode-sheet")
            tap("Mark as watched")
            assertTrue("the server was not told", sent(server, "POST /UserPlayedItems/$BELL_TOWER"))

            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("season-watched")) }
            assertTrue("the season has no Watched", waitForTag("season-watched"))
            rule.onNodeWithTag("season-watched").assertIsOff()
            rule.onNodeWithTag("season-watched").performClick()
            assertTrue(
                "the season does not show each episode watched",
                waitUntil(5_000) { runCatching { rule.onNodeWithTag("season-watched").assertIsOn() }.isSuccess },
            )
            assertTrue("the server was not told of the season", sent(server, "POST /UserPlayedItems/$SEASON_2"))
            SystemClock.sleep(600)
            screenshot("season-watched")

            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("my-list")) }
            rule.onNodeWithTag("my-list").performClick()
            rule.onNodeWithTag("my-list").assertIsOn()
            assertTrue("the server was not told of the favourite", sent(server, "POST /UserFavoriteItems/$TIDEWATER"))
        }
    }

    @Test
    fun the_film_actions_fit_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES + MARKED, token = TOKEN).use { server ->
            signIn(server)
            rule.runOnUiThread {
                rule.activity.setContent {
                    val density = LocalDensity.current
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDensity provides Density(density.density, LARGEST_FONT)) {
                                    App(rule.activity.core)
                                }
                            }
                        }
                    }
                }
            }
            assertTrue("the Home never showed", waitFor("Continue watching"))
            tap("The Quiet Harbour")
            assertTrue("the film's page never showed", waitForTag("my-list"))
            rule.onNodeWithTag("watched").performScrollTo()
            SystemClock.sleep(800)
            screenshot("narrow")
            val width = with(rule.density) { NARROW.dp.toPx() }
            whole("play", "Resume", width)
            whole("my-list", "Favorite", width)
            whole("watched", "Watched", width)
        }
    }

    /**
     * The action [tag] lies whole inside [width], and so does its [label] as drawn. The labels have
     * no line limit, so none is ellipsized; the layout read through the semantics is not used: under
     * the density this test sets it answers lines wider than the text drawn.
     */
    private fun whole(tag: String, label: String, width: Float) {
        val action = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        assertTrue("$tag is cut: $action in $width", action.left >= 0f && action.right <= width + 0.5f && action.width > 1f)
        val text = rule.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
        assertTrue("$label is cut: $text in $width", text.left >= 0f && text.right <= width + 0.5f && text.width > 1f)
        assertTrue("$label lies outside its action: $text in $action", text.left >= action.left - 0.5f && text.right <= action.right + 0.5f)
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val LOW_WATER = "e0000000000000000000000000000021"
        const val BELL_TOWER = "e0000000000000000000000000000022"

        /** What Jellyfin answers to a mark, whatever the method: the user's data of the item. */
        val MARKED: Map<String, Any> = listOf(HARBOUR, TIDEWATER, SEASON_2, LOW_WATER, BELL_TOWER).flatMap { id ->
            listOf(
                "/UserPlayedItems/$id" to """{"Played":true,"PlaybackPositionTicks":0}""",
                "/UserFavoriteItems/$id" to """{"IsFavorite":true,"PlaybackPositionTicks":0}""",
            )
        }.toMap()
    }
}
