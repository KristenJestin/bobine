package org.bobine.app

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.LARGEST_FONT
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.NARROW
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SERIES_LIBRARY
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.bobine.app.PeopleAndCollectionsOnTheEmulatorTest.Companion.PEOPLE_AND_COLLECTIONS
import org.bobine.app.TitlePagesOnTheEmulatorTest.Held
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Home's libraries as tiles and its menu as a card (#384), in the real app over the real Rust
 * core and a fake server inside the test (invented libraries), at 360 dp wide, with the phone's
 * font and Android's largest. A screenshot of each.
 */
class HomeTilesOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun until(what: String, condition: () -> Boolean) = waitFor(what, 20_000, condition)

    private fun bounds(tag: String): Rect = rule.onAllNodesWithTag(tag).onFirst().fetchSemanticsNode().boundsInRoot

    private val screen get() = with(rule.density) { NARROW.dp.toPx() }

    private fun signIn(server: FakeServer) {
        until("the sign-in never showed") { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        until("the Home never showed") { shown("Continue watching") }
    }

    /** The app again, [NARROW] wide, its font [scale] times the normal one, over [downloads]. */
    private fun narrow(downloads: Downloads?, scale: Float = 1f) {
        val start = Any()
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                key(start) {
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                                    App(rule.activity.core, downloads)
                                }
                            }
                        }
                    }
                }
            }
        }
        until("the Home never showed") { shown("Continue watching") }
        SystemClock.sleep(800)
        idle()
    }

    /**
     * Each tile of [tiles] (its tag to its name) shown now: one button saying its name once, its
     * name whole on one line, all of one width.
     */
    private fun assertTiles(step: String, tiles: Map<String, String>) {
        val widths = tiles.map { (tag, name) ->
            val node = rule.onNodeWithTag(tag).fetchSemanticsNode()
            assertEquals("$step: $tag does not say its name once", listOf(name), node.config.getOrNull(SemanticsProperties.Text)?.map { it.text })
            assertEquals("$step: $tag is not one button", Role.Button, node.config.getOrNull(SemanticsProperties.Role))
            assertEquals("$step: $tag says more than its name", null, node.config.getOrNull(SemanticsProperties.ContentDescription))
            val layout = mutableListOf<TextLayoutResult>()
            val words = rule.onAllNodes(hasText(name) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).onFirst()
            words.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            // The width the name needs in the width it has: a text that never wraps says it
            // overflows even when it is whole.
            val laid = layout.first()
            val needs = laid.multiParagraph.maxIntrinsicWidth
            val has = words.fetchSemanticsNode().size.width
            assertTrue("$step: $name is cut in its tile: ${laid.lineCount} lines, $needs px in $has", laid.lineCount == 1 && needs <= has + 1f)
            // Its own width, whatever the edge of the screen leaves of it.
            node.size.width
        }
        assertTrue("$step: the tiles are not of one width: $widths", widths.all { abs(it - widths.first()) <= 1 })
    }

    /** The row of tiles scrolled to [tag]: it ends inside the screen. */
    private fun assertScrollsTo(step: String, tag: String) {
        rule.onNodeWithTag("libraries").performScrollToNode(hasTestTag(tag))
        idle()
        val last = bounds(tag)
        assertTrue("$step: the row does not scroll to $tag: $last in $screen", last.right <= screen + 0.5f && last.left >= 0f)
    }

    private fun openMenu() {
        rule.onNodeWithTag("menu").performClick()
        until("the menu never opened") { tagged("sign-out") }
        SystemClock.sleep(600)
        idle()
    }

    private fun closeMenu() {
        // The phone's Back, to the menu's own window.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        idle()
        until("the menu stays") { !tagged("sign-out") }
    }

    private fun windowTop(text: String) = rule.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.top

    @Test
    fun four_tiles_fit_360_dp_and_the_menu_shows_the_account_and_the_downloads_to_come() {
        FakeServer(ROUTES + PEOPLE_AND_COLLECTIONS + libraries("Films", "Series", "Concerts"), token = TOKEN).use { server ->
            signIn(server)
            val downloads = Held().apply {
                set("d1", DownloadState.Downloading, 1_000)
                set("d2", DownloadState.Paused("Paused"), 1_000)
                set("d3", DownloadState.Done, SIZE)
            }
            narrow(downloads)
            until("the Home's libraries do not end with Collections") { tagged("collections") }
            val four = mapOf("library-Films" to "Films", "library-Series" to "Series", "library-Concerts" to "Concerts", "collections" to "Collections")
            screenshot("home")
            assertTiles("four tiles", four)
            val boxes = four.keys.map { bounds(it) }
            assertTrue("four tiles do not all lie on the screen at 360 dp: $boxes", boxes.all { it.left >= 0f && it.right <= screen + 0.5f })
            assertTrue("the tiles are not on one line: $boxes", boxes.all { abs(it.top - boxes.first().top) <= 1f })
            rule.onNodeWithTag("libraries").performTouchInput { swipeLeft() }
            idle()
            assertEquals("four tiles at 360 dp scroll", boxes.first().left, bounds("library-Films").left, 1f)

            // Each tile opens what its pill opened.
            rule.onNodeWithTag("library-Films").performClick()
            until("the Films tile does not open its grid") { tagged("grid") && shown("Amber Fields") }
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            until("Back does not go to the Home") { tagged("collections") }
            rule.onNodeWithTag("collections").performClick()
            until("the Collections tile does not open the collections") { shown("Harbour Trilogy") }
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            until("Back does not go to the Home") { tagged("menu") }

            // The menu: the account, then each action in its order, two downloads still to come.
            openMenu()
            screenshot("menu")
            assertTrue("the menu does not show the user's letter", tagged("menu-initial"))
            assertTrue("the menu does not show the user", shown(USER))
            assertTrue("the menu does not show the server", shown("Invented Lighthouse"))
            val order = listOf(USER, "Downloads", "Open a file", "Settings", "Sign out").map(::windowTop)
            assertEquals("the menu is not in its order", order.sorted(), order)
            val count = rule.onNodeWithTag("downloads-to-come", useUnmergedTree = true).fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            assertTrue("the downloads to come are not said beside Downloads: $count", count?.startsWith("2 ") == true)
            val said = rule.onNodeWithTag("menu-downloads").fetchSemanticsNode().config
            assertEquals("Downloads is not one line saying its name", listOf("Downloads"), said.getOrNull(SemanticsProperties.Text)?.map { it.text })
            assertTrue("the screen reader does not say the downloads to come", said.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()?.startsWith("2 ") == true)
            rule.onNodeWithTag("menu-downloads").performClick()
            until("Downloads does not open the downloads") { tagged("downloads-title") }
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            until("Back does not go to the Home") { tagged("menu") }

            // The largest font: the names whole, the row scrolling to the last; the menu whole,
            // scrolling to Sign out. Nothing to come: no number.
            narrow(Held(), LARGEST_FONT)
            until("the Home's libraries do not end with Collections") { tagged("collections") || tagged("library-Films") }
            screenshot("home-largest-font")
            assertTiles("the largest font", four.filterKeys(::tagged))
            assertScrollsTo("the largest font", "collections")
            assertTiles("the largest font, scrolled", four.filterKeys(::tagged))
            screenshot("home-largest-font-scrolled")
            openMenu()
            screenshot("menu-largest-font")
            assertFalse("a number of downloads to come shows with none", tagged("downloads-to-come"))
            rule.onNodeWithTag("sign-out").performScrollTo()
            idle()
            rule.onNodeWithTag("sign-out").assertIsDisplayed()
            val words = mutableListOf<TextLayoutResult>()
            rule.onNode(hasText("Sign out"), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(words) }
            assertFalse("Sign out is cut at the largest font", words.first().hasVisualOverflow)
            screenshot("menu-largest-font-scrolled")
            closeMenu()
        }
    }

    @Test
    fun seven_libraries_keep_a_readable_width_and_the_row_scrolls_to_the_last() {
        val seven = listOf("Films", "Series", "Concerts", "Documentaries", "Kids", "Anime", "Stand-up")
        FakeServer(ROUTES + libraries(*seven.toTypedArray()), token = TOKEN).use { server ->
            signIn(server)
            // No downloads on this phone: no such line in the menu.
            narrow(null)
            screenshot("seven")
            val tiles = seven.associateBy { "library-$it" }
            assertTiles("seven libraries", tiles.filterKeys(::tagged))
            val first = bounds("library-Films")
            assertTrue("seven tiles are squeezed into the screen: $first", first.width * 7 > screen)
            assertScrollsTo("seven libraries", "library-Stand-up")
            assertTiles("seven libraries, scrolled", tiles.filterKeys(::tagged))
            screenshot("seven-scrolled")

            openMenu()
            screenshot("menu-no-downloads")
            assertFalse("the menu offers Downloads on a phone that keeps none", tagged("menu-downloads"))
            assertTrue("the menu has no Open a file", shown("Open a file"))
            closeMenu()
        }
    }

    private companion object {
        /** The size of a finished download of [Held]. */
        const val SIZE = 1_400_000_000L

        /**
         * The server's libraries named [names] (Films and Series as the browsing test has them, each
         * other one a library of films with nothing in it yet).
         */
        fun libraries(vararg names: String): Map<String, Any> {
            val ids = names.mapIndexed { at, name ->
                when (name) {
                    "Films" -> FILMS
                    "Series" -> SERIES_LIBRARY
                    else -> "${at + 3}".repeat(32)
                }
            }
            val views = names.zip(ids).map { (name, id) ->
                val kind = if (id == SERIES_LIBRARY) "tvshows" else "movies"
                """{"Name":"$name","Id":"$id","CollectionType":"$kind","Type":"CollectionFolder"}"""
            }
            val empty = ids.filter { it != FILMS && it != SERIES_LIBRARY }.flatMap { id ->
                listOf("/Items/Latest?ParentId=$id" to "[]", "/Items?ParentId=$id" to items())
            }
            return mapOf("/UserViews" to items(*views.toTypedArray())) + empty
        }
    }
}
