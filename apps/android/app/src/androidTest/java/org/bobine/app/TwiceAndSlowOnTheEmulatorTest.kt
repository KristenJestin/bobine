package org.bobine.app

import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.AMBER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.BELL_TOWER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.COPPER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FIRST_LIGHT
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_1
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_2
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A slow series and a title twice (#333), in the real app over the real Rust core and a fake server
 * inside the test (the browsing test's invented titles): a season whose episodes take two seconds,
 * a playlist that holds a film twice, the same title twice in a row, a grid and a season. Each
 * closed the app; a screenshot of each.
 */
class TwiceAndSlowOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** How many nodes say exactly [text]. */
    private fun exactly(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    /** Whether [condition] came in time; what the app threw (a crash) is thrown, never taken for a wait. */
    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        try {
            rule.waitUntil(timeoutMs) { condition() }
        } catch (late: ComposeTimeoutException) {
            // Not in time: the assertion says what did not come.
        }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun bounds(tag: String): Rect = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot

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
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** Tidewater's page, from its poster in the Series library. */
    private fun openTidewater() {
        tap("Series")
        assertTrue("the Series library never showed", waitUntil { rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().isNotEmpty() })
        rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
        assertTrue("the series' page never showed", waitForTag("series") && waitForTag("season-pill"))
    }

    @Test
    fun a_series_whose_episodes_take_two_seconds_shows_their_placeholders_then_them() {
        val routes = ROUTES + mapOf(
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_1" to { SystemClock.sleep(SLOW_MS); items(FIRST_LIGHT) },
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to { SystemClock.sleep(SLOW_MS); items(LOW_WATER, BELL_TOWER) },
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            openTidewater()
            assertTrue("the episodes' placeholders never showed", waitUntil(5_000) { tagged("placeholder-episode") })
            val placeholder = bounds("placeholder-episode")
            screenshot("slow-placeholders")
            assertTrue("the episodes never came", waitUntil { tagged("episode") })
            SystemClock.sleep(800)
            val episode = bounds("episode")
            screenshot("slow-episodes")
            val slack = with(rule.density) { 2.dp.toPx() }
            assertTrue("the episodes did not come where their placeholders stood: $placeholder, then $episode", kotlin.math.abs(episode.top - placeholder.top) <= slack)
            assertTrue("a placeholder is not an episode's height: $placeholder, $episode", placeholder.height in episode.height * 0.5f..episode.height * 1.5f)

            // Another season, as slow: its placeholders, then its episode, the app still open.
            rule.onNodeWithTag("season-pill").performClick()
            assertTrue("the seasons never showed", waitForTag("seasons-sheet"))
            tap("Season 1")
            assertTrue("the other season's placeholders never showed", waitUntil(5_000) { tagged("placeholder-episode") })
            assertTrue("the other season's episode never came", waitFor("First Light"))
            assertTrue("the series' page is gone", tagged("series"))
            SystemClock.sleep(800)
            screenshot("slow-other-season")
        }
    }

    @Test
    fun a_playlist_that_holds_a_film_twice_scrolls_to_its_bottom() {
        // Jellyfin gives as each line's PlaylistItemId the title's own id: twice the same.
        val lines = PLAYLIST.map { (id, name) -> placed(film(id, name, 2001), id) }
        val routes = ROUTES + mapOf(
            "/Items?IncludeItemTypes=Playlist" to items("""{"Id":"$TWICE","Name":"Twice","Type":"Playlist","MediaType":"Video"}"""),
            "/Playlists/$TWICE/Items" to items(*lines.toTypedArray()),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.PLAYLISTS}"))
            idle()
            assertTrue("the Home shows no playlist", waitForTag("playlist-Twice"))
            assertEquals("the server's playlist", 15, PLAYLIST.size)
            rule.onNodeWithTag("playlist-Twice").performClick()
            assertTrue("the playlist never showed", waitForTag("playlist") && waitFor("Play all"))
            assertTrue("the film twice in a row is not twice", waitUntil(5_000) { exactly("The Quiet Harbour") == 2 })
            SystemClock.sleep(800)
            screenshot("playlist-twice-top")

            // Its bottom: The Quiet Harbour a third time, after Copper Sky twice apart.
            rule.onNodeWithTag("playlist").performScrollToIndex(PLAYLIST.size)
            idle()
            assertTrue("the playlist's last line never showed", waitFor(PLAYLIST[PLAYLIST.size - 2].second))
            SystemClock.sleep(800)
            screenshot("playlist-twice-bottom")

            // The last line opens its title.
            rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag("playlist"))).onLast().performClick()
            assertTrue("the last line did not open The Quiet Harbour", waitForTag("film") && waitFor("A lighthouse keeper"))
            back()
            assertTrue("Back did not come to the playlist", waitForTag("playlist"))

            // Back at the top, the second of the two lines opens its title, and a long press takes out
            // that line alone.
            rule.onNodeWithTag("playlist").performScrollToIndex(0)
            idle()
            assertTrue("the film twice in a row is not twice at the top", waitUntil(5_000) { exactly("The Quiet Harbour") == 2 })
            rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag("playlist"))).onLast().performClick()
            assertTrue("the second line did not open The Quiet Harbour", waitForTag("film"))
            back()
            assertTrue("Back did not come to the playlist", waitForTag("playlist") && waitUntil(5_000) { exactly("The Quiet Harbour") == 2 })
            rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag("playlist"))).onLast().performTouchInput { longClick() }
            assertTrue("no Undo after a long press", waitForTag("undo"))
            assertTrue("the long press did not take out one line alone", waitUntil(5_000) { exactly("The Quiet Harbour") == 1 })
            SystemClock.sleep(800)
            screenshot("playlist-twice-taken-out")
            rule.onNodeWithTag("undo").performClick()
            assertTrue("Undo did not bring the line back", waitUntil(5_000) { exactly("The Quiet Harbour") == 2 })
            assertTrue("the playlist is gone", tagged("playlist"))
        }
    }

    @Test
    fun a_long_playlist_with_a_title_twice_twelve_lines_apart_is_swiped_to_its_bottom() {
        // The shape that closed the app on a phone: 37 films, one of them at the 23rd and the 35th line.
        val lines = LONG.map { (id, name) -> placed(film(id, name, 2001), id) }
        val routes = ROUTES + mapOf(
            "/Items?IncludeItemTypes=Playlist" to items("""{"Id":"$TWICE","Name":"Twice","Type":"Playlist","MediaType":"Video"}"""),
            "/Playlists/$TWICE/Items" to items(*lines.toTypedArray()),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.PLAYLISTS}"))
            idle()
            assertTrue("the Home shows no playlist", waitForTag("playlist-Twice"))
            rule.onNodeWithTag("playlist-Twice").performClick()
            assertTrue("the playlist never showed", waitForTag("playlist") && waitFor("37 titles"))
            // Swiped by a finger, as on the phone, never a jump: each swipe lays out the lines it passes.
            var swipes = 0
            while (!shown(LONG.last().second) && swipes < 40) {
                rule.onNodeWithTag("playlist").performTouchInput { swipeUp(durationMillis = 300) }
                idle()
                SystemClock.sleep(150)
                swipes++
            }
            repeat(3) {
                rule.onNodeWithTag("playlist").performTouchInput { swipeUp(durationMillis = 300) }
                idle()
            }
            SystemClock.sleep(800)
            screenshot("long-playlist-bottom")
            assertTrue("the playlist's bottom never showed in $swipes swipes", shown(LONG.last().second))
            assertTrue("the playlist is gone", tagged("playlist"))
        }
    }

    @Test
    fun the_same_title_twice_in_a_row_a_grid_and_a_season_closes_nothing() {
        val harbour = film(HARBOUR, "The Quiet Harbour", 1998)
        val amber = film(AMBER, "Amber Fields", 2011)
        val routes = ROUTES + mapOf(
            "/Items/Latest?ParentId=$FILMS" to "[$harbour,$harbour,$amber]",
            "/Shows/NextUp" to items(LOW_WATER, LOW_WATER),
            "/Items?ParentId=$FILMS" to items(amber, amber, harbour),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(LOW_WATER, LOW_WATER, BELL_TOWER),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            val row = "row-${Slots.library(FILMS)}"
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag(row))
            idle()
            assertTrue("the row never showed its film twice", waitUntil { rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag(row))).fetchSemanticsNodes().size == 2 })
            SystemClock.sleep(800)
            screenshot("twice-in-a-row")

            // Next up twice, and its See all: a grid of its cards.
            val nextUp = "row-${Slots.NEXT_UP}"
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag(nextUp))
            idle()
            assertTrue("Next up never showed its episode twice", waitUntil { rule.onAllNodes(hasText("Low Water", substring = true) and hasAnyAncestor(hasTestTag(nextUp))).fetchSemanticsNodes().size == 2 })
            rule.onNode(hasText("See all") and hasAnyAncestor(hasTestTag(nextUp))).performClick()
            assertTrue("See all never showed the episode twice", waitUntil { rule.onAllNodes(hasText("Low Water", substring = true) and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().size == 2 })
            screenshot("twice-in-see-all")
            back()

            // The library's grid.
            assertTrue("the Home is gone", waitForTag("home"))
            rule.onNodeWithTag("home").performScrollToIndex(0)
            idle()
            tap("Films")
            assertTrue("the library never showed the film twice", waitUntil { rule.onAllNodes(hasText("Amber Fields") and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().size == 2 })
            screenshot("twice-in-a-grid")
            back()

            // A season.
            assertTrue("the Home is gone", waitForTag("home"))
            rule.onNodeWithTag("home").performScrollToIndex(0)
            idle()
            openTidewater()
            assertTrue("the season never showed its episode twice", waitUntil { exactly("1. Low Water") == 2 })
            SystemClock.sleep(800)
            screenshot("twice-in-a-season")
            assertEquals("the season's episodes", 3, rule.onAllNodes(hasTestTag("episode")).fetchSemanticsNodes().size)
        }
    }

    private companion object {
        /** How long the slow server takes to answer a season's episodes. */
        const val SLOW_MS = 2_000L

        const val TWICE = "p0000000000000000000000000000033"

        /** [json], an item, at the place [entry] of a playlist. */
        fun placed(json: String, entry: String) = json.replaceFirst("{", """{"PlaylistItemId":"$entry",""")

        /** Invented films, enough for the playlist to scroll. */
        val MORE = (1..10).map { n -> "f00000000000000000000000000001${"%02d".format(n)}" to "Reel ${'A' + n - 1}" }

        /** 37 films, The Quiet Harbour at the 23rd and the 35th line, the others once each. */
        val LONG: List<Pair<String, String>> = (1..37).map { n ->
            if (n == 23 || n == 35) HARBOUR to "The Quiet Harbour" else "f00000000000000000000000000002${"%02d".format(n)}" to "Long Reel $n"
        }

        /** The Quiet Harbour twice in a row, then once more at the end; Copper Sky twice apart. */
        val PLAYLIST: List<Pair<String, String>> = listOf(HARBOUR to "The Quiet Harbour", HARBOUR to "The Quiet Harbour", COPPER to "Copper Sky") +
            MORE.take(5) + listOf(COPPER to "Copper Sky") + MORE.drop(5) + listOf(HARBOUR to "The Quiet Harbour")
    }
}
