package org.bobine.app

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.LISTS
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.TOP
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The order of the Home's rows (#284), in the real app over the real Rust core and a fake server
 * inside the test, on a phone 360 dp wide: the titles in progress first in wide cards, Edit Home's
 * sheet, a row moved by its handle and with TalkBack's actions, a row hidden, the featured picture
 * first and lower, kept when the app opens again, every row hidden. A screenshot of each.
 */
class HomeOrderOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** How many times the app was opened in this test. */
    private var opened = 0

    /** The app opened again, signed in, on a phone [NARROW] dp wide: its Home made anew. */
    private fun openNarrow() {
        val round = ++opened
        rule.runOnUiThread {
            rule.activity.setContent {
                key(round) {
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) { App(rule.activity.core, Phone.downloads(rule.activity)) }
                        }
                    }
                }
            }
        }
        assertTrue("the Home never showed", waitUntil { tagged("edit-home") || tagged("home") })
    }

    private fun editHome() {
        rule.onNodeWithTag("home").performScrollToNode(hasTestTag("edit-home"))
        rule.onNodeWithTag("edit-home").performClick()
        assertTrue("Edit Home opens no sheet", waitForTag("edit-home-sheet"))
        SystemClock.sleep(600)
        idle()
    }

    private fun closeSheet() {
        // The phone's Back, to the sheet's own window: the activity's would leave the Home.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        idle()
        assertTrue("the sheet stays", waitUntil { !tagged("edit-home-sheet") })
        rule.onNodeWithTag("home").performScrollToIndex(0)
        idle()
    }

    /** The rows of Edit Home, top to bottom. */
    private fun sheetOrder(): List<String> =
        listOf(Slots.FEATURED, Slots.CONTINUE_WATCHING, Slots.NEXT_UP, Slots.MY_LIST, FILMS_ROW, SERIES_ROW, Slots.PLAYLISTS).sortedBy { bounds("slot-$it").top }

    /** TalkBack's action [label] on the row [slot] of Edit Home. */
    private fun talkBack(slot: String, label: String) {
        val actions = rule.onNodeWithTag("slot-$slot").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val action = actions.firstOrNull { it.label == label }
        assertTrue("TalkBack offers no $label on $slot: ${actions.map { it.label }}", action != null)
        rule.runOnUiThread { action!!.action() }
        idle()
    }

    @Test
    fun the_titles_in_progress_come_first_and_edit_home_moves_and_hides_the_rows() {
        FakeServer(ROUTES + TOP + LISTS, token = TOKEN).use { server ->
            signIn(server)
            openNarrow()

            // The titles in progress come first, wide, with the time left; the featured picture is hidden.
            assertTrue("Continue watching shows no wide card", waitForTag("wide-$HARBOUR"))
            assertTrue("the time left of a film", waitFor("1h 30m left"))
            assertTrue("the time left of an episode", waitFor("S2 · E1 · 40m left"))
            assertFalse("the featured picture shows at first", tagged("featured"))
            assertTrue("Next up is above Continue watching", bounds("row-${Slots.CONTINUE_WATCHING}").top < bounds("row-${Slots.NEXT_UP}").top)
            SystemClock.sleep(1_000)
            screenshot("home")

            // See all of the Favorites opens their place, then the Home is there again.
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.MY_LIST}"))
            assertTrue("the row is not called Favorites", shown("Favorites"))
            rule.onNode(hasText("See all") and hasAnyAncestor(hasTestTag("row-${Slots.MY_LIST}"))).performClick()
            assertTrue("See all of the Favorites does not open their place", waitForTag("parts"))
            assertFalse("See all of the Favorites opened a page over the Home", tagged("back"))
            rule.onNodeWithTag("place-home").performClick()
            assertTrue("the Home never came back", waitForTag("home"))
            rule.onNodeWithTag("home").performScrollToIndex(0)

            editHome()
            assertEquals(
                "Edit Home lists the rows in another order",
                listOf(Slots.FEATURED, Slots.CONTINUE_WATCHING, Slots.NEXT_UP, Slots.MY_LIST, FILMS_ROW, SERIES_ROW, Slots.PLAYLISTS),
                sheetOrder(),
            )
            screenshot("sheet")
            // Open whole: the last row's switch is in sight, and pressed.
            rule.onNodeWithTag("show-$SERIES_ROW").assertIsDisplayed().performClick()
            rule.onNodeWithTag("show-$SERIES_ROW").assertIsOff().performClick()
            rule.onNodeWithTag("show-$SERIES_ROW").assertIsOn()
            rule.onNodeWithTag("show-${Slots.PLAYLISTS}").assertIsDisplayed()

            // Recently added in Films dragged by its handle above Next up and the Favorites.
            rule.onNodeWithTag("grip-$FILMS_ROW", useUnmergedTree = true).performTouchInput {
                val row = 52.dp.toPx()
                down(center)
                // Two rows and the touch slop: past one and a half rows, short of two and a half.
                repeat(40) { moveBy(Offset(0f, -row * 2f / 40)) }
                repeat(4) { moveBy(Offset(0f, -4.dp.toPx())) }
                up()
            }
            idle()
            assertEquals(
                "the row dragged did not move two rows up",
                listOf(Slots.FEATURED, Slots.CONTINUE_WATCHING, FILMS_ROW, Slots.NEXT_UP, Slots.MY_LIST, SERIES_ROW, Slots.PLAYLISTS),
                sheetOrder(),
            )

            // Without dragging: TalkBack's Move up and Move down.
            talkBack(Slots.MY_LIST, "Move up")
            talkBack(Slots.FEATURED, "Move down")
            talkBack(Slots.FEATURED, "Move up")
            assertEquals(
                "TalkBack's actions did not move the rows",
                listOf(Slots.FEATURED, Slots.CONTINUE_WATCHING, FILMS_ROW, Slots.MY_LIST, Slots.NEXT_UP, SERIES_ROW, Slots.PLAYLISTS),
                sheetOrder(),
            )
            val first = rule.onNodeWithTag("slot-${Slots.FEATURED}").fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertFalse("the first row offers Move up", first.any { it.label == "Move up" })

            // The featured picture shown, first: on top, under the status bar. Next up hidden.
            rule.onNodeWithTag("show-${Slots.FEATURED}").performClick()
            rule.onNodeWithTag("show-${Slots.NEXT_UP}").performClick()
            idle()
            screenshot("moved")
            closeSheet()
            assertTrue("the featured picture is not on top", waitForTag("featured"))
            assertTrue("the featured picture is not under the status bar", bounds("featured").top <= 1f)
            SystemClock.sleep(1_000)
            screenshot("featured-first")
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.MY_LIST}"))
            assertFalse("Next up, hidden, still shows", tagged("row-${Slots.NEXT_UP}"))
            assertTrue("Recently added in Films is not above the Favorites", bounds("row-$FILMS_ROW").top < bounds("row-${Slots.MY_LIST}").top)

            // The featured picture lower: a card among the rows.
            editHome()
            talkBack(Slots.FEATURED, "Move down")
            talkBack(Slots.FEATURED, "Move down")
            closeSheet()
            assertFalse("the featured picture is still on top", tagged("featured"))
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag("featured-card"))
            assertTrue("the featured picture shows no card", waitForTag("featured-card"))
            SystemClock.sleep(1_000)
            screenshot("featured-lower")

            // The app opened again: the order is the same.
            openNarrow()
            assertTrue("the order was not kept", waitUntil { tagged("home") })
            assertFalse("the featured picture came back on top", tagged("featured"))
            rule.onNodeWithTag("home").performScrollToNode(hasTestTag("featured-card"))
            assertTrue("the featured picture lost its place", waitForTag("featured-card"))

            // Every row hidden: Edit Home is still in reach, and brings one back.
            editHome()
            listOf(Slots.FEATURED, Slots.CONTINUE_WATCHING, FILMS_ROW, Slots.MY_LIST, SERIES_ROW, Slots.PLAYLISTS).forEach {
                rule.onNodeWithTag("show-$it").performClick()
            }
            idle()
            closeSheet()
            assertTrue("Edit Home is out of reach with every row hidden", waitForTag("edit-home"))
            assertFalse("a row hidden still shows", tagged("row-${Slots.CONTINUE_WATCHING}"))
            assertFalse("every row hidden says the server is empty", shown("Nothing here yet"))
            screenshot("all-hidden")
            editHome()
            rule.onNodeWithTag("show-${Slots.CONTINUE_WATCHING}").performClick()
            closeSheet()
            assertTrue("a row shown again does not come back", waitForTag("row-${Slots.CONTINUE_WATCHING}"))

            // Edit Home from the Settings too.
            rule.onNodeWithTag("menu").performClick()
            rule.onNodeWithTag("settings-menu").performClick()
            assertTrue("the Settings have no Edit Home", waitForTag("settings-edit-home"))
            rule.onNodeWithTag("settings-edit-home").performClick()
            assertTrue("the Settings' Edit Home opens no sheet", waitForTag("edit-home-sheet"))
            SystemClock.sleep(600)
            screenshot("settings-sheet")
        }
    }

    @Test
    fun a_tap_on_a_title_in_progress_plays_it_from_where_it_stopped_and_its_name_opens_its_page() {
        FakeServer(ROUTES + TOP + LISTS, token = TOKEN).use { server ->
            signIn(server)
            assertTrue(waitForTag("wide-title-$HARBOUR"))
            rule.onNodeWithTag("wide-title-$HARBOUR", useUnmergedTree = true).performClick()
            assertTrue("a tap on its name opens no page", waitFor("4K HDR10"))
            back()
            // The picture opens the page too (#294): the viewer looking for the film finds it.
            assertTrue("the card has no picture", waitForTag("wide-picture-$HARBOUR"))
            // Beside the play button, which sits in the middle of the picture.
            rule.onNodeWithTag("wide-picture-$HARBOUR", useUnmergedTree = true).performTouchInput { click(percentOffset(0.15f, 0.5f)) }
            assertTrue("a tap on its picture opens no page", waitFor("4K HDR10"))
            assertFalse("a tap on its picture plays it", server.requests.any { "/Items/$HARBOUR/PlaybackInfo" in it })
            back()
            // Only the round button plays: a thumb's size, a button named for TalkBack.
            assertTrue(waitForTag("wide-play-$HARBOUR"))
            val button = rule.onNodeWithTag("wide-play-$HARBOUR", useUnmergedTree = true)
            button.assert(hasContentDescription("Play The Quiet Harbour"))
            button.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            val drawn = bounds("wide-play-$HARBOUR")
            val thumb = with(rule.density) { 48.dp.toPx() }
            assertTrue("the play button is smaller than a thumb: $drawn", drawn.width >= thumb - 0.5f && drawn.height >= thumb - 0.5f)
            screenshot("wide-play-button")
            // A long press on it, as on the rest of the card, opens the title's actions.
            button.performTouchInput { longClick() }
            assertTrue("a long press on the play button opens no actions", waitForTag("action-open"))
            rule.onNodeWithTag("action-open").performClick()
            assertTrue("Open from the actions opens no page", waitFor("4K HDR10"))
            back()
            assertTrue(waitForTag("wide-play-$HARBOUR"))
            rule.onNodeWithTag("wide-play-$HARBOUR", useUnmergedTree = true).performClick()
            // The film opens where it stopped (0:20:00), without asking: never the choice of where
            // to start, which a page's Play shows once the server answered.
            assertTrue(
                "the picture did not ask the server to play the film",
                waitUntil(30_000) { server.requests.any { "/Items/$HARBOUR/PlaybackInfo" in it } },
            )
            SystemClock.sleep(2_000)
            idle()
            screenshot("picture-tapped")
            assertFalse("the picture asks where to start", shown("Resume at") || tagged("start-choice"))
            back()
        }
    }

    companion object {
        const val NARROW = 360
        val FILMS_ROW = Slots.library(FILMS)
        val SERIES_ROW = Slots.library(BrowseOnTheEmulatorTest.SERIES_LIBRARY)
    }
}
