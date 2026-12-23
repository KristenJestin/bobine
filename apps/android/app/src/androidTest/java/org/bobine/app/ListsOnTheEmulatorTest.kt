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
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.AMBER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.COPPER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.series
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * My list and the playlists (#237) in the real app, over the real Rust core and a fake server
 * inside the test (the browsing test's invented titles): My list, a playlist, a title taken out and
 * brought back, the sheet "Add to a playlist", and My list empty. A screenshot of each.
 */
class ListsOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** How many nodes say exactly [text]. */
    private fun exactly(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun longPress(text: String) = rule.onAllNodes(hasText(text)).onFirst().performTouchInput { longClick() }

    /** Whether the server was sent [line] (`DELETE /Playlists/<id>/Items`), waiting for it. */
    private fun sent(server: FakeServer, line: String, timeoutMs: Long = 20_000) =
        waitUntil(timeoutMs) { server.requests.toList().any { it.startsWith("$line?") || it.startsWith("$line ") } }

    /** What a press on a poster lands on: the posters named so, the row, the bar, the keyboard, a sheet. */
    private fun pressState(): String {
        val posters = rule.onAllNodes(hasText("Amber Fields")).fetchSemanticsNodes().map { it.boundsInWindow }
        val texts = rule.onAllNodes(hasText("Amber Fields"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInWindow }
        val row = rule.onAllNodes(hasText("Recently added", substring = true)).fetchSemanticsNodes().map { it.boundsInWindow }
        val bar = rule.onAllNodes(hasTestTag("places")).fetchSemanticsNodes().map { it.boundsInWindow }
        var keyboard = false
        rule.runOnUiThread {
            keyboard = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        val sheet = rule.onAllNodes(hasTestTag("actions"), useUnmergedTree = true).fetchSemanticsNodes().size
        val dialogs = rule.onAllNodes(isDialog()).fetchSemanticsNodes().size
        return "posters $posters, texts $texts, row heading $row, bar $bar, keyboard $keyboard, sheets $sheet, dialogs $dialogs"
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

    private fun openMyList() {
        assertTrue("the Home has no My list", waitForTag("place-lists"))
        rule.onNodeWithTag("place-lists").performClick()
    }

    @Test
    fun my_list_shows_the_favourites_and_a_playlist_its_titles_and_a_title_taken_out_comes_back_with_undo() {
        FakeServer(ROUTES + LISTS, token = TOKEN).use { server ->
            signIn(server)
            openMyList()
            assertTrue("My list never showed", waitFor("Amber Fields"))
            SystemClock.sleep(800)
            screenshot("my-list")
            assertTrue("no part Playlists", waitForTag("part-Playlists"))
            rule.onNodeWithTag("part-Playlists").performClick()
            assertTrue("the playlists never showed", waitFor("Rainy Sundays"))
            assertTrue("the playlist's count", shown("3 titles"))

            rule.onNodeWithTag("playlist-Rainy Sundays").performClick()
            assertTrue("the playlist never showed", waitFor("Play all") && waitFor("Copper Sky"))
            assertTrue("an episode says its place", shown("S2 · E1 · Low Water"))
            assertTrue("a title watched says so", shown("Watched"))
            SystemClock.sleep(800)
            screenshot("playlist")

            // Taken out, and Undo left to pass: the server is told.
            longPress("Copper Sky")
            assertTrue("no Undo after a long press", waitForTag("undo"))
            assertTrue("the title did not go at once", waitUntil(5_000) { exactly("Copper Sky") == 0 })
            screenshot("taken-out")
            assertTrue(
                "the server was not told once Undo passed",
                sent(server, "DELETE /Playlists/$RAINY_SUNDAYS/Items", timeoutMs = 15_000),
            )
            assertTrue("the place taken out was not Copper Sky's", server.requests.toList().any { "entryIds=$COPPER_ENTRY" in it })

            // Taken out, and Undo pressed at once: it comes back, and the server is told nothing.
            longPress("The Quiet Harbour")
            assertTrue("no Undo after a long press", waitUntil(5_000) { exactly("The Quiet Harbour") == 0 })
            rule.onNodeWithTag("undo").performClick()
            assertTrue("Undo did not bring it back", waitUntil(5_000) { exactly("The Quiet Harbour") == 1 })
            // Past the time Undo is offered, on the test's clock that runs the app's effects.
            rule.mainClock.advanceTimeBy(PlaylistModel.UNDO_MS + 1_000)
            idle()
            SystemClock.sleep(1_000)
            assertFalse("Undo asked the server anyway", server.requests.toList().any { "entryIds=$HARBOUR_ENTRY" in it })
        }
    }

    @Test
    fun a_poster_puts_its_title_in_a_playlist_and_in_a_new_one() {
        FakeServer(ROUTES + LISTS, token = TOKEN).use { server ->
            signIn(server)
            // The sign-in's keyboard down, the bar shows; the films' row is under it until the Home
            // scrolls to it. The poster is pressed once it is whole above the bar.
            rule.runOnUiThread {
                val window = rule.activity.window
                WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            }
            assertTrue("the bar never showed", waitForTag("place-lists"))
            idle()
            // The row is composed ahead of the list's end, not placed: its poster's bounds are empty
            // there, and the scrolls to a node stop at once. The Home is swiped until it shows.
            val poster = rule.onAllNodes(hasText("Amber Fields")).onFirst()
            val bar = rule.onNodeWithTag("places").fetchSemanticsNode().boundsInWindow
            fun whole() = rule.onAllNodes(hasText("Amber Fields")).fetchSemanticsNodes().firstOrNull()?.boundsInWindow
                ?.let { it.width > 0f && it.height > 0f && it.top >= 0f && it.bottom <= bar.top } == true
            repeat(8) {
                if (!whole()) {
                    rule.onNodeWithTag("home").performTouchInput { swipeUp(startY = centerY, endY = centerY - 400f) }
                    idle()
                }
            }
            val at = poster.fetchSemanticsNode().boundsInWindow
            assertTrue("the poster ($at) is not whole above the bar ($bar)", whole())
            screenshot("before-press")
            val before = pressState()
            longPress("Amber Fields")
            if (!waitForTag("actions")) {
                screenshot("no-sheet")
                fail("a long press on a poster opened no sheet: before the press $before; after it ${pressState()}")
            }
            tap("Add to a playlist")
            assertTrue("the sheet never listed the playlists", waitForTag("playlist-sheet") && waitFor("Watchlist"))
            SystemClock.sleep(800)
            screenshot("add-sheet")

            tap("Watchlist")
            assertTrue("the server was not asked to put it in", sent(server, "POST /Playlists/$WATCHLIST/Items"))
            assertTrue("the title sent was not Amber Fields", server.requests.toList().any { it.startsWith("POST /Playlists/$WATCHLIST/Items") && "ids=$AMBER" in it })

            rule.onNodeWithTag("new-playlist").performClick()
            assertTrue("New playlist asks no name", waitForTag("new-playlist-name"))
            rule.onNodeWithTag("new-playlist-name").performTextInput("Road trip")
            rule.onNodeWithTag("new-playlist-create").performClick()
            assertTrue("the server was not asked to make it", sent(server, "POST /Playlists"))
            assertTrue("the new playlist does not show", waitFor("Road trip"))
            SystemClock.sleep(800)
            screenshot("new-playlist")
        }
    }

    /** The left of the first poster named [title]. */
    private fun left(title: String) = rule.onAllNodes(hasText(title)).onFirst().fetchSemanticsNode().boundsInWindow.left

    @Test
    fun my_list_shows_films_series_and_playlists_apart_sorted_as_chosen() {
        FakeServer(ROUTES + LISTS, token = TOKEN).use { server ->
            signIn(server)
            openMyList()
            assertTrue("the parts never showed", waitForTag("part-All") && waitFor("Amber Fields") && waitFor("Tidewater"))
            assertTrue("the sort is not said", shown("Last added first"))
            assertFalse("the playlists stayed at the top of All", shown("Rainy Sundays"))
            SystemClock.sleep(800)
            screenshot("my-list-all")

            rule.onNodeWithTag("part-Films").performClick()
            assertTrue("Films shows a series", waitUntil { exactly("Tidewater") == 0 })
            assertTrue("Films lost a film", shown("Amber Fields") && shown("The Quiet Harbour"))
            SystemClock.sleep(600)
            screenshot("my-list-films")

            rule.onNodeWithTag("part-Series").performClick()
            assertTrue("Series shows a film", waitUntil { exactly("Amber Fields") == 0 } && shown("Tidewater"))
            SystemClock.sleep(600)
            screenshot("my-list-series")

            // All, sorted A to Z: The Quiet Harbour, by Q, comes before Tidewater.
            rule.onNodeWithTag("part-All").performClick()
            assertTrue(waitFor("Amber Fields") && waitFor("The Quiet Harbour"))
            assertTrue("the last added first: Tidewater before The Quiet Harbour", left("Tidewater") < left("The Quiet Harbour"))
            rule.onNodeWithTag("sort").performClick()
            assertTrue("the sort opens no sheet", waitForTag("sheet") && waitFor("Year"))
            SystemClock.sleep(600)
            screenshot("my-list-sort")
            tap("Title")
            assertTrue("the page does not say the sort", waitFor("A to Z"))
            assertTrue(
                "not sorted A to Z",
                waitUntil(5_000) { left("Amber Fields") < left("The Quiet Harbour") && left("The Quiet Harbour") < left("Tidewater") },
            )
            SystemClock.sleep(600)
            screenshot("my-list-a-to-z")

            rule.onNodeWithTag("part-Playlists").performClick()
            assertTrue("the playlists never showed", waitFor("Rainy Sundays") && waitFor("Watchlist"))
            rule.onNodeWithTag("sort").performClick()
            assertTrue("the playlists' sort opens no sheet", waitForTag("sheet") && waitFor("Last added"))
            assertTrue("a playlist offers a year", exactly("Year") == 0)
            SystemClock.sleep(600)
            screenshot("my-list-playlists-sort")
            tap("Last added")
            assertTrue("the sheet stays", waitUntil(5_000) { rule.onAllNodes(hasTestTag("sheet")).fetchSemanticsNodes().isEmpty() })
            SystemClock.sleep(600)
            screenshot("my-list-playlists")

            // Back on My list from the Home: the same part.
            rule.onNodeWithTag("place-home").performClick()
            assertTrue("the Home never showed", waitFor("Continue watching"))
            openMyList()
            assertTrue("the part was not kept", waitFor("Rainy Sundays") && exactly("Amber Fields") == 0)
        }
    }

    @Test
    fun the_parts_fit_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES + LISTS, token = TOKEN).use { server ->
            signIn(server)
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
            openMyList()
            assertTrue("the parts never showed", waitForTag("part-All") && waitFor("Amber Fields"))
            SystemClock.sleep(800)
            screenshot("my-list-narrow")
            val width = with(rule.density) { NARROW.dp.toPx() }
            val sort = rule.onNodeWithTag("sort").fetchSemanticsNode().boundsInWindow
            assertTrue("the sort is cut: $sort in $width", sort.right <= width + 0.5f && sort.left >= 0f)
            ListPart.entries.forEach { part ->
                val button = rule.onNodeWithTag("part-${part.name}")
                button.performScrollTo()
                idle()
                val around = button.fetchSemanticsNode().boundsInWindow
                val text = rule.onNode(hasText(part.label) and hasAnyAncestor(hasTestTag("part-${part.name}")), useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInWindow
                assertTrue("${part.label} is cut: its words $text in $around", text.left >= around.left - 0.5f && text.right <= around.right + 0.5f && text.top >= around.top - 0.5f && text.bottom <= around.bottom + 0.5f)
                assertTrue("${part.label} is under the sort: $around, sort $sort", around.right <= sort.left + 0.5f && around.left >= -0.5f)
            }
            rule.onNodeWithTag("part-Playlists").performClick()
            assertTrue("the playlists never showed", waitFor("Rainy Sundays"))
            SystemClock.sleep(600)
            screenshot("my-list-narrow-playlists")
        }
    }

    @Test
    fun my_list_empty_says_how_to_fill_it() {
        val empty = mapOf(
            "/Items?Filters=IsFavorite" to items(),
            "/Items?IncludeItemTypes=Playlist" to items(),
        )
        FakeServer(ROUTES + empty, token = TOKEN).use { server ->
            signIn(server)
            openMyList()
            assertTrue("My list empty says nothing", waitFor(MY_LIST_EMPTY))
            SystemClock.sleep(800)
            screenshot("my-list-empty")
        }
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val RAINY_SUNDAYS = "p0000000000000000000000000000001"
        const val WATCHLIST = "p0000000000000000000000000000002"
        const val ROAD_TRIP = "p0000000000000000000000000000009"
        const val HARBOUR_ENTRY = "a1000000000000000000000000000001"
        const val COPPER_ENTRY = "a1000000000000000000000000000003"

        /** [json], an item, at the place [entry] of a playlist. */
        fun placed(json: String, entry: String) = json.replaceFirst("{", """{"PlaylistItemId":"$entry",""")

        fun playlist(id: String, name: String) = """{"Id":"$id","Name":"$name","Type":"Playlist","MediaType":"Video"}"""

        /** My list, the last added first; Rainy Sundays and Watchlist; what Jellyfin answers to a change. */
        val LISTS: Map<String, Any> = mapOf(
            "/Items?Filters=IsFavorite" to items(
                film(AMBER, "Amber Fields", 2011, ""","UserData":{"IsFavorite":true,"Played":false}"""),
                series(TIDEWATER, "Tidewater", 2021),
                film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"IsFavorite":true,"Played":false}"""),
            ),
            "/Items?IncludeItemTypes=Playlist" to items(playlist(RAINY_SUNDAYS, "Rainy Sundays"), playlist(WATCHLIST, "Watchlist")),
            "/Playlists/$RAINY_SUNDAYS/Items" to items(
                placed(film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"Played":true}"""), HARBOUR_ENTRY),
                placed(LOW_WATER, "a1000000000000000000000000000002"),
                placed(film(COPPER, "Copper Sky", 1987), COPPER_ENTRY),
            ),
            "/Playlists/$WATCHLIST/Items" to items(),
            "/Playlists" to """{"Id":"$ROAD_TRIP"}""",
            "/Playlists/$ROAD_TRIP/Items" to items(placed(film(AMBER, "Amber Fields", 2011), "a1000000000000000000000000000009")),
        )
    }
}
