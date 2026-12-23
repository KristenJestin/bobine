package org.bobine.app

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.LibraryToolsOnTheEmulatorTest.Companion.DRAMAS
import org.bobine.app.LibraryToolsOnTheEmulatorTest.Companion.LIBRARY
import org.bobine.app.LibraryToolsOnTheEmulatorTest.Companion.LONG_GENRE
import org.bobine.app.LibraryToolsOnTheEmulatorTest.Companion.NINETIES
import org.bobine.app.LibraryToolsOnTheEmulatorTest.Companion.NINETIES_DRAMAS
import org.bobine.app.LibraryToolsOnTheEmulatorTest.Companion.TITLES
import org.bobine.core.Library
import org.bobine.core.LibraryAsk
import org.bobine.core.LibraryKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The one line of tools of every page that lists titles (#301): the filters as chips at the left,
 * the order an icon at the right with its line under it, on a library, a genre's page and the Favorites,
 * on a phone 360 dp wide. The fake server answers each filter as Jellyfin would.
 */
class TitleToolsOnTheEmulatorTest : EmulatorTest() {
    /** The choices of a library live as long as the app: each test opens it as new. */
    @Before
    fun forgetTheChoices() = LibraryAsks.forget()

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs, condition) }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    /** Taps [text] in the sheet, drawn over the rest. */
    private fun choose(text: String) = rule.onAllNodes(hasText(text)).onLast().performClick()

    private fun countShown(total: Int) =
        rule.onAllNodes(hasTestTag("count") and hasText("$total")).fetchSemanticsNodes().isNotEmpty()

    private fun line(says: String) = waitUntil { rule.onAllNodes(hasTestTag("sorted") and hasText(says)).fetchSemanticsNodes().isNotEmpty() }

    private fun semantics(tag: String): SemanticsConfiguration = rule.onNodeWithTag(tag).fetchSemanticsNode().config

    /** A mark inside a chip, merged into it for TalkBack. */
    private fun mark(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun sheetGone() = waitUntil(5_000) { !tagged("sheet") }

    /** The app on a phone [NARROW] wide, at [font] times the font's size. */
    private fun narrow(font: Float = 1f) {
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                            CompositionLocalProvider(LocalDensity provides Density(density.density, font)) {
                                App(rule.activity.core, Phone.downloads(rule.activity))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun signIn(server: FakeServer, font: Float = 1f) {
        rule.waitUntil(20_000) { tagged("address") }
        // The field holds the last test's server.
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never came", waitFor("Continue watching"))
        narrow(font)
        assertTrue("the Home never came on a narrow phone", waitFor("Continue watching"))
    }

    private fun openFilms() {
        assertTrue("the Home has no Films", waitForTag("library-Films"))
        rule.onNodeWithTag("library-Films").performClick()
        assertTrue("the library has no tools", waitForTag("sort"))
        assertTrue("the library shows no poster", waitFor(TITLES.first()))
        assertTrue("the count is not the library's", waitUntil { countShown(TITLES.size) })
    }

    private fun pickGenre(genre: String) {
        rule.onNodeWithTag("chip-genre").performClick()
        assertTrue("the genres never came", waitFor(genre))
        choose(genre)
        assertTrue("the genre's sheet stays", sheetGone())
    }

    @Test
    fun the_order_opens_from_its_icon_and_the_line_says_it() {
        FakeServer(LIBRARY + MY_LIST).use { server ->
            signIn(server)
            openFilms()
            assertTrue("the line does not say the library's order", line("Title, A to Z"))
            val tools = screenshot("library")
            rule.onNodeWithTag("sort").performClick()
            assertTrue("the order's icon opens no sheet", waitForTag("sheet") && waitFor("Release year"))
            screenshotAfter("library-sort", tools)
            choose("Date added")
            assertTrue("the line does not say the new order", line("Last added first"))

            // The Favorites: the same icon, the same sheet, its line.
            rule.onNodeWithTag("place-lists").performClick()
            assertTrue("the Favorites never showed", waitForTag("sort") && waitForTag("sorted"))
            rule.onNodeWithTag("sort").performClick()
            assertTrue("the Favorites' icon opens no sheet", waitForTag("sheet") && waitFor("Year"))
            SystemClock.sleep(600)
            screenshot("favorites-sort")
            choose("Title")
            assertTrue("the Favorites' line does not say the order", line("Title, A to Z"))
            SystemClock.sleep(600)
            screenshot("favorites")

            // A genre's page: the library on that genre alone, titled with it.
            rule.runOnUiThread {
                rule.activity.setContent {
                    BobineTheme {
                        Box(Modifier.width(NARROW.dp).fillMaxHeight().background(Ink)) {
                            val scope = rememberCoroutineScope()
                            val model = remember {
                                LibraryModel(rule.activity.core, Library(FILMS, "Films", LibraryKind.Films), scope, ask = LibraryAsk(genre = "Drama")).apply { need(0) }
                            }
                            LibraryScreen(model, rememberLazyGridState(), open = {}, back = {}, title = "Drama")
                        }
                    }
                }
            }
            assertTrue("the genre's page shows not its films", waitUntil { countShown(DRAMAS.size) })
            assertTrue("the genre's page does not say its order", line("Title, A to Z"))
            assertTrue("the genre's chip does not name it", rule.onAllNodes(hasTestTag("chip-genre") and hasText("Drama")).fetchSemanticsNodes().isNotEmpty())
            val genre = screenshot("genre")
            rule.onNodeWithTag("sort").performClick()
            assertTrue("the genre's page opens no sheet", waitForTag("sheet") && waitFor("Rating"))
            screenshotAfter("genre-sort", genre)
            choose("Rating")
            assertTrue("the genre's line does not say the new order", line("Best rated first"))
        }
    }

    @Test
    fun a_switch_a_list_and_an_action_never_look_the_same() {
        FakeServer(LIBRARY).use { server ->
            signIn(server)
            openFilms()
            val unwatched = semantics("chip-unwatched")
            assertEquals("Unwatched is not a switch", Role.Switch, unwatched.getOrNull(SemanticsProperties.Role))
            assertEquals("Unwatched is not off", ToggleableState.Off, unwatched.getOrNull(SemanticsProperties.ToggleableState))
            assertTrue("Unwatched off shows a tick", !mark("unwatched-tick"))
            val genre = semantics("chip-genre")
            assertEquals("Genre is not a list", Role.DropdownList, genre.getOrNull(SemanticsProperties.Role))
            assertEquals("Genre does not say what it is", listOf("Genre"), genre.getOrNull(SemanticsProperties.ContentDescription))
            assertTrue("Genre has no chevron", mark("genre-chevron"))
            assertTrue("Genre unchosen has a cross", !tagged("remove-genre"))

            rule.onNodeWithTag("chip-unwatched").performClick()
            assertTrue("Unwatched is not on", waitUntil(5_000) { semantics("chip-unwatched").getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On })
            assertTrue("Unwatched on shows no tick", mark("unwatched-tick"))
            pickGenre("Drama")
            assertTrue("the dramas never came", waitUntil { countShown(DRAMAS.size) })
            val chosen = semantics("chip-genre")
            assertEquals("Genre chosen does not say what it is", listOf("Genre"), chosen.getOrNull(SemanticsProperties.ContentDescription))
            assertEquals("Genre chosen does not say its choice", "Drama", chosen.getOrNull(SemanticsProperties.StateDescription))
            assertTrue("Genre chosen keeps its chevron", !mark("genre-chevron"))
            val cross = semantics("remove-genre")
            assertEquals("the cross is not a button", Role.Button, cross.getOrNull(SemanticsProperties.Role))
            assertEquals("the cross does not say what it does", listOf("Remove the genre"), cross.getOrNull(SemanticsProperties.ContentDescription))
            assertTrue("a Clear pill is still there", !shown("Clear"))
            SystemClock.sleep(600)
            screenshot("switch-and-genre-on")

            // A press on the chosen word opens the list again.
            rule.onNodeWithTag("chip-genre").performClick()
            assertTrue("the chosen genre opens no list", waitForTag("sheet") && waitFor("Mystery"))
            assertTrue("the sheet does not check the chosen genre", rule.onAllNodes(hasContentDescription("Chosen") and hasAnyAncestor(hasTestTag("sheet"))).fetchSemanticsNodes().size == 1)
            SystemClock.sleep(600)
            screenshot("genre-sheet")
            choose("Drama")
            assertTrue(sheetGone())
            rule.onNodeWithTag("chip-decade").performClick()
            assertTrue("the decades never came", waitForTag("sheet") && waitFor("1990s"))
            SystemClock.sleep(600)
            screenshot("decade-sheet")
        }
    }

    @Test
    fun a_filter_goes_with_its_own_cross_and_the_others_stay() {
        FakeServer(LIBRARY).use { server ->
            signIn(server)
            openFilms()
            rule.onNodeWithTag("chip-unwatched").performClick()
            pickGenre("Drama")
            rule.onNodeWithTag("chip-decade").performClick()
            assertTrue("the decades never came", waitFor("1990s"))
            choose("1990s")
            assertTrue("the nineties' dramas never came", waitUntil { countShown(NINETIES_DRAMAS.size) })

            rule.onNodeWithTag("remove-genre").performClick()
            assertTrue("the posters did not follow the cross", waitUntil { countShown(NINETIES.size) })
            assertTrue("the genre's chip still names it", waitUntil(5_000) { rule.onAllNodes(hasTestTag("chip-genre") and hasText("Genre")).fetchSemanticsNodes().isNotEmpty() })
            assertTrue("the decade went with the genre", rule.onAllNodes(hasTestTag("chip-decade") and hasText("1990s")).fetchSemanticsNodes().isNotEmpty())
            assertEquals("Unwatched went with the genre", ToggleableState.On, semantics("chip-unwatched").getOrNull(SemanticsProperties.ToggleableState))
            assertTrue(
                "the server was not asked the unwatched nineties",
                server.requests.any {
                    it.contains("isPlayed=false", ignoreCase = true) && it.contains("years=", ignoreCase = true) && !it.contains("genres=", ignoreCase = true)
                },
            )
            SystemClock.sleep(600)
            screenshot("genre-removed")
        }
    }

    @Test
    fun the_chips_slide_under_nothing() {
        FakeServer(LIBRARY).use { server ->
            signIn(server, font = LARGEST_FONT)
            openFilms()
            rule.onNodeWithTag("chip-unwatched").performClick()
            pickGenre(LONG_GENRE)
            SystemClock.sleep(600)
            screenshot("largest-font")
            val width = with(rule.density) { NARROW.dp.toPx() }
            val sort = rule.onNodeWithTag("sort").fetchSemanticsNode().boundsInWindow
            assertTrue("the order's icon is cut: $sort in $width", sort.right <= width + 0.5f && sort.left >= 0f)
            listOf("chip-unwatched", "chip-genre", "remove-genre", "chip-decade").forEach { tag ->
                val chip = rule.onNodeWithTag(tag)
                chip.performScrollTo()
                idle()
                val at = chip.fetchSemanticsNode().boundsInWindow
                assertTrue("$tag slides under the order: $at, the order $sort", at.right <= sort.left + 0.5f && at.left >= -0.5f)
                assertTrue("$tag is cut in height: $at", at.height > 0f)
            }
            assertTrue("the order's icon moved", rule.onNodeWithTag("sort").fetchSemanticsNode().boundsInWindow == sort)
            SystemClock.sleep(600)
            screenshot("largest-font-scrolled")
        }
    }

    @Test
    fun nothing_matches_and_its_button_takes_every_filter_away() {
        FakeServer(LIBRARY).use { server ->
            signIn(server)
            openFilms()
            rule.onNodeWithTag("chip-unwatched").performClick()
            pickGenre("Western")
            assertTrue("nothing says no title matches", waitFor("Nothing matches these filters."))
            SystemClock.sleep(600)
            screenshot("nothing-matches")
            rule.onNodeWithTag("clear-filters").performClick()
            assertTrue("the button does not show the library again", waitUntil { countShown(TITLES.size) })
            assertEquals("Unwatched stayed on", ToggleableState.Off, semantics("chip-unwatched").getOrNull(SemanticsProperties.ToggleableState))
            assertTrue("the genre stayed", rule.onAllNodes(hasTestTag("chip-genre") and hasText("Genre")).fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test
    fun the_sheets_are_the_apps_one_sheet() {
        FakeServer(LIBRARY).use { server ->
            signIn(server)
            openFilms()
            listOf("sort" to "Sort by", "chip-genre" to "Genre", "chip-decade" to "Decade").forEach { (opener, title) ->
                rule.onNodeWithTag(opener).performClick()
                assertTrue("$opener opens no sheet", waitForTag("sheet"))
                assertTrue("$opener's sheet is not titled $title", waitUntil(5_000) { rule.onAllNodes(hasText(title) and hasAnyAncestor(hasTestTag("sheet"))).fetchSemanticsNodes().isNotEmpty() })
                assertTrue(
                    "$opener's sheet checks no line as the app's sheets do",
                    waitUntil(5_000) { rule.onAllNodes(hasContentDescription("Chosen") and hasAnyAncestor(hasTestTag("sheet"))).fetchSemanticsNodes().size == 1 },
                )
                // To the sheet's own window, as the phone's Back does.
                InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                assertTrue("$opener's sheet does not close on Back", sheetGone())
            }
        }
    }

    @Test
    fun what_was_chosen_is_kept_when_the_page_comes_back() {
        FakeServer(LIBRARY).use { server ->
            signIn(server)
            openFilms()
            rule.onNodeWithTag("chip-unwatched").performClick()
            pickGenre("Drama")
            rule.onNodeWithTag("sort").performClick()
            assertTrue(waitForTag("sheet") && waitFor("Release year"))
            choose("Release year")
            assertTrue(line("Newest first"))
            rule.onNodeWithTag("back").performClick()
            assertTrue("the Home never came back", waitForTag("library-Films"))
            rule.onNodeWithTag("library-Films").performClick()
            assertTrue("the library never came back", waitForTag("sort"))
            assertTrue("the order was not kept", line("Newest first"))
            assertTrue("the genre was not kept", waitForTag("remove-genre") && rule.onAllNodes(hasTestTag("chip-genre") and hasText("Drama")).fetchSemanticsNodes().isNotEmpty())
            assertEquals("Unwatched was not kept", ToggleableState.On, semantics("chip-unwatched").getOrNull(SemanticsProperties.ToggleableState))
            SystemClock.sleep(600)
            screenshot("kept")
        }
    }

    private companion object {
        const val NARROW = 360

        /** The Favorites: two films of the library, no playlist. */
        val MY_LIST: Map<String, Any> = mapOf(
            "/Items?Filters=IsFavorite" to BrowseOnTheEmulatorTest.items(
                BrowseOnTheEmulatorTest.film("f1" + "0".repeat(31), TITLES[0], 1950),
                BrowseOnTheEmulatorTest.film("f1" + "1".padStart(31, '0'), TITLES[1], 1957),
            ),
            "/Items?IncludeItemTypes=Playlist" to BrowseOnTheEmulatorTest.items(),
        )

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
    }
}
