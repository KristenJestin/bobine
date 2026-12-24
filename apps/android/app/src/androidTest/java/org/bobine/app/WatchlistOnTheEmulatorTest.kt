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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.AMBER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.BELL_TOWER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.COPPER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watchlist on the phone (#338), in the real app over the real Rust core and a fake server
 * inside the test (the browsing test's invented titles): its tile on the Home with three posters,
 * one and none; its page with both parts, only watched titles, and empty; its lines in the
 * Settings; its button on a film's and a series' page. Each one a screenshot, and again on a phone
 * [NARROW] wide with Android's largest font.
 */
class WatchlistOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** Whether the server was sent [line] (`POST /Playlists/<id>/Items`), waiting for it. */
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

    /** The app again, on a phone [NARROW] wide with Android's largest font. */
    private fun narrowWithTheLargestFont() {
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                            CompositionLocalProvider(LocalDensity provides Density(density.density, LARGEST_FONT)) {
                                App(rule.activity.core, Phone.downloads(rule.activity))
                            }
                        }
                    }
                }
            }
        }
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** The Home scrolled to the watchlist's tile, which says [words]. */
    private fun toTheTile(words: String) {
        // Read after the Home's rows showed (a first sign-in, the emulator under load), the
        // watchlist waits for the next time the Home shows, so that nothing moves: back from the Settings.
        if (!waitUntil(5_000) { tagged("watchlist-tile") }) {
            openTheSettings()
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            idle()
        }
        assertTrue("the Home has no watchlist", waitUntil { tagged("watchlist-tile") })
        runCatching { rule.onNodeWithTag("home").performScrollToNode(hasTestTag("watchlist-tile")) }
        assertTrue("the tile does not say $words", waitUntil { rule.onAllNodes(hasTestTag("watchlist-tile") and hasText(words, substring = true)).fetchSemanticsNodes().isNotEmpty() })
        SystemClock.sleep(800)
    }

    /** The watchlist's page, from its tile. */
    private fun openThePage() {
        rule.onNodeWithTag("watchlist-tile").performClick()
        assertTrue("the watchlist's page never showed", waitForTag("watchlist"))
    }

    private fun openTheSettings() {
        assertTrue("the Home has no menu", waitForTag("menu"))
        rule.onNodeWithTag("menu").performClick()
        assertTrue("the Home's menu has no Settings", waitForTag("settings-menu"))
        rule.onNodeWithTag("settings-menu").performClick()
        assertTrue("the Settings did not open", waitForTag("settings-page"))
    }

    /** The actions of [row] (`film-actions`) on one line, whole on the narrow phone. */
    private fun onOneLine(row: String, vararg tags: String) {
        val width = with(rule.density) { NARROW.dp.toPx() }
        val shown = tags.map { bounds(it) }
        val top = shown.first().top
        shown.forEachIndexed { at, it ->
            assertTrue("${tags[at]} is not on the actions' line: $it, the first at $top", kotlin.math.abs(it.top - top) < 1f)
            assertTrue("${tags[at]} is cut: $it in $width", it.left >= 0f && it.right <= width + 0.5f)
        }
        assertTrue("the actions' line is cut", bounds(row).right <= width + 0.5f)
        // Their names at one size: none larger than the one beside it.
        val sizes = tags.associateWith { tag ->
            val label = rule.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                .fetchSemanticsNodes().first()
            val layout = mutableListOf<TextLayoutResult>()
            label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
            layout.first().layoutInput.style.fontSize
        }
        assertEquals("the actions' names are not one size: $sizes", 1, sizes.values.toSet().size)
    }

    @Test
    fun the_tile_shows_the_next_three_posters_and_the_page_both_parts() {
        FakeServer(ROUTES + watchlist(AMBER_LISTED, COPPER_LISTED, LOW_WATER_LISTED, BELL_TOWER_LISTED, HARBOUR_WATCHED), token = TOKEN).use { server ->
            signIn(server)
            toTheTile("3 to watch")
            screenshot("tile-three")
            openThePage()
            assertTrue("the page lists no watched title", waitFor("Leaves in 7 days"))
            assertTrue("the series is not one poster with its episodes left", shown("2 episodes left"))
            assertTrue("the page has no Play all", tagged("play-all"))
            SystemClock.sleep(800)
            screenshot("page")

            narrowWithTheLargestFont()
            toTheTile("3 to watch")
            screenshot("tile-three-narrow")
            openThePage()
            assertTrue("the page lists no watched title", waitFor("Leaves in 7 days"))
            SystemClock.sleep(800)
            screenshot("page-narrow")
            runCatching { rule.onNodeWithTag("watchlist").performScrollToNode(hasTestTag("keep-$HARBOUR")) }
            SystemClock.sleep(600)
            screenshot("page-narrow-watched")
            val width = with(rule.density) { NARROW.dp.toPx() }
            assertTrue("Keep is cut", bounds("keep-$HARBOUR").right <= width + 0.5f)
        }
    }

    @Test
    fun the_tile_with_one_title_to_watch_shows_one_poster() {
        FakeServer(ROUTES + watchlist(AMBER_LISTED, HARBOUR_WATCHED), token = TOKEN).use { server ->
            signIn(server)
            toTheTile("1 to watch")
            screenshot("tile-one")
            narrowWithTheLargestFont()
            toTheTile("1 to watch")
            screenshot("tile-one-narrow")
        }
    }

    @Test
    fun with_only_watched_titles_the_tile_says_nothing_to_watch_and_the_page_lists_them() {
        FakeServer(ROUTES + watchlist(HARBOUR_WATCHED), token = TOKEN).use { server ->
            signIn(server)
            toTheTile("Nothing to watch")
            screenshot("tile-none")
            openThePage()
            assertTrue("the page lists no watched title", waitFor("Leaves in 7 days"))
            assertFalse("the page offers to play nothing", tagged("play-all"))
            SystemClock.sleep(800)
            screenshot("page-only-watched")

            narrowWithTheLargestFont()
            toTheTile("Nothing to watch")
            screenshot("tile-none-narrow")
            openThePage()
            assertTrue("the page lists no watched title", waitFor("Leaves in 7 days"))
            SystemClock.sleep(800)
            screenshot("page-only-watched-narrow")
        }
    }

    @Test
    fun an_empty_watchlist_says_how_to_fill_it() {
        FakeServer(ROUTES + watchlist(), token = TOKEN).use { server ->
            signIn(server)
            toTheTile("Nothing to watch")
            openThePage()
            assertTrue("the empty page says nothing", waitFor(WATCHLIST_EMPTY))
            SystemClock.sleep(800)
            screenshot("page-empty")
            narrowWithTheLargestFont()
            toTheTile("Nothing to watch")
            openThePage()
            assertTrue("the empty page says nothing", waitFor(WATCHLIST_EMPTY))
            SystemClock.sleep(800)
            screenshot("page-empty-narrow")
        }
    }

    @Test
    fun the_settings_choose_the_watchlist_and_how_long_watched_titles_stay() {
        FakeServer(ROUTES + watchlist(AMBER_LISTED), token = TOKEN).use { server ->
            signIn(server)
            openTheSettings()
            runCatching { rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("watchlist-delay")) }
            assertTrue("the Settings do not say the watchlist chosen", waitUntil { shown("Watchlist") && shown("After 7 days") })
            SystemClock.sleep(800)
            screenshot("settings")
            rule.onNodeWithTag("watchlist-setting").performClick()
            assertTrue("the watchlist's sheet did not open", waitForTag("watchlist-sheet"))
            assertTrue("the sheet does not offer the playlists", shown("Rainy Sundays") && tagged("watchlist-none") && tagged("watchlist-new"))
            SystemClock.sleep(800)
            screenshot("settings-sheet")

            narrowWithTheLargestFont()
            openTheSettings()
            runCatching { rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("watchlist-delay")) }
            assertTrue("the Settings do not say the watchlist chosen", waitUntil { shown("After 7 days") })
            SystemClock.sleep(800)
            screenshot("settings-narrow")
            rule.onNodeWithTag("watchlist-delay").performClick()
            assertTrue("the delays' sheet did not open", waitForTag("watchlist-delay-sheet"))
            SystemClock.sleep(800)
            screenshot("settings-delay-narrow")
        }
    }

    @Test
    fun the_film_and_the_series_pages_have_the_watchlist_button_on_one_line_with_the_trailer() {
        val trailer = ""","RemoteTrailers":[{"Url":"$YOUTUBE"}]"""
        val routes = ROUTES + watchlist(LOW_WATER_LISTED, BELL_TOWER_LISTED) + mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.removeSuffix("}") + trailer + "}",
            "/Items/$TIDEWATER" to TIDEWATER_DETAIL.replaceFirst("\"People\":[]", "\"People\":[]$trailer"),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            narrowWithTheLargestFont()
            rule.onAllNodes(hasText("The Quiet Harbour")).onFirst().performClick()
            assertTrue("the film's page has no Watchlist", waitForTag("watchlist-button") && waitForTag("trailer"))
            runCatching { rule.onNodeWithTag("film-actions").performScrollTo() }
            SystemClock.sleep(800)
            screenshot("film-narrow")
            onOneLine("film-actions", "watchlist-button", "my-list", "watched", "start-over", "trailer")
            // Not in the watchlist: a press puts it in, at once.
            rule.onNodeWithTag("watchlist-button").performClick()
            assertTrue("the server was not asked to put the film in", sent(server, "POST /Playlists/$WATCHLIST/Items"))
            SystemClock.sleep(600)
            screenshot("film-narrow-added")

            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            assertTrue(waitForTag("home"))
            rule.onAllNodes(hasText("Tidewater")).onFirst().performClick()
            assertTrue("the series' page has no Watchlist", waitForTag("series") && waitForTag("watchlist-button") && waitForTag("trailer"))
            runCatching { rule.onNodeWithTag("series-actions").performScrollTo() }
            SystemClock.sleep(800)
            screenshot("series-narrow")
            onOneLine("series-actions", "watchlist-button", "my-list", "trailer")
        }
    }

    @Test
    fun with_no_watchlist_chosen_nothing_changes() {
        val routes = ROUTES + LISTS + mapOf("/DisplayPreferences/bobine" to """{"Id":"bobine","CustomPrefs":{}}""")
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            SystemClock.sleep(1_500)
            assertFalse("the Home has a watchlist", tagged("watchlist-tile") || tagged("watchlist-tile-placeholder"))
            rule.onAllNodes(hasText("The Quiet Harbour")).onFirst().performClick()
            assertTrue("the film's page never showed", waitForTag("my-list"))
            assertFalse("the film's page has a Watchlist", tagged("watchlist-button"))
        }
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val YOUTUBE = "https://www.youtube.com/watch?v=aBcDeFgHiJk"
        const val RAINY_SUNDAYS = "p0000000000000000000000000000001"
        const val WATCHLIST = "p0000000000000000000000000000002"

        /** [json], an item, at the place [entry] of a playlist. */
        fun placed(json: String, entry: String) = json.replaceFirst("{", """{"PlaylistItemId":"$entry",""")

        fun playlist(id: String, name: String) = """{"Id":"$id","Name":"$name","Type":"Playlist","MediaType":"Video"}"""

        val AMBER_LISTED = placed(film(AMBER, "Amber Fields", 2011), "a1000000000000000000000000000001")
        val COPPER_LISTED = placed(film(COPPER, "Copper Sky", 1987), "a1000000000000000000000000000002")
        val LOW_WATER_LISTED = placed(LOW_WATER, "a1000000000000000000000000000003")
        val BELL_TOWER_LISTED = placed(BELL_TOWER, "a1000000000000000000000000000004")
        val HARBOUR_WATCHED = placed(film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"Played":true}"""), "a1000000000000000000000000000005")

        /** The playlists: Rainy Sundays, and Watchlist, which holds [entries]. */
        val LISTS: Map<String, Any> = mapOf(
            "/Items?IncludeItemTypes=Playlist" to items(playlist(RAINY_SUNDAYS, "Rainy Sundays"), playlist(WATCHLIST, "Watchlist")),
            "/Playlists/$RAINY_SUNDAYS/Items" to items(),
        )

        /** Watchlist chosen as the watchlist, its watched titles leaving after 7 days, holding [entries]. */
        fun watchlist(vararg entries: String): Map<String, Any> = LISTS + mapOf(
            "/DisplayPreferences/bobine" to """{"Id":"bobine","CustomPrefs":{"watchlist.playlist":"$WATCHLIST","watchlist.leave":"7"}}""",
            "/Playlists/$WATCHLIST/Items" to items(*entries),
        )
    }
}
