package org.bobine.app

import android.os.SystemClock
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
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.AMBER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.COPPER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ORCHARD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.series
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Similar titles (#374), the last row of a film's and a series' page, in the real app over the
 * real Rust core and a fake server inside the test (the browsing test's invented titles): the row
 * shows the titles the server suggests, a tap opens one, Back comes back to the page where it was;
 * a title with none suggested shows no row; a long press on one offers a poster's actions, and its
 * heart follows. A screenshot of the row on each page.
 */
class SimilarTitlesOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [condition], or fails saying [what] (with a screenshot of the screen then). */
    private fun until(what: String, condition: () -> Boolean) = waitFor(what, 20_000, condition)

    private fun showing(what: String, text: String) = until(what) { shown(text) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    private fun signIn(server: FakeServer) {
        until("the sign-in never showed") { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        showing("the Home never showed", "Continue watching")
    }

    /** A poster of the similar titles' row, by its title. */
    private fun suggested(title: String) = hasText(title) and hasAnyAncestor(hasTestTag("similar"))

    private fun inRow(title: String) = rule.onAllNodes(suggested(title)).fetchSemanticsNodes().isNotEmpty()

    /** Where the row stands on the screen: the same after Back, the page was kept where it was. */
    private fun rowTop() = rule.onNodeWithTag("similar").fetchSemanticsNode().boundsInRoot.top

    @Test
    fun a_film_with_similar_titles_shows_them_and_back_comes_back_to_the_same_place() {
        FakeServer(ROUTES + SIMILAR).use { server ->
            signIn(server)
            tap("The Quiet Harbour")
            showing("the film's page never came", "4K HDR10")
            until("the film's page shows no similar titles") { tagged("similar") }
            rule.onNodeWithTag("similar").performScrollTo()
            until("the row does not show the titles the server suggests") { inRow("Copper Sky") && inRow("Amber Fields") }
            assertTrue("the row has no heading", shown("Similar titles"))
            SystemClock.sleep(800)
            screenshot("film-similar")
            val top = rowTop()

            // A tap opens the title's page; the server suggests nothing beside it: no row, no heading.
            rule.onAllNodes(suggested("Copper Sky")).onFirst().performClick()
            showing("a tap on a similar title does not open its page", COPPER_OVERVIEW)
            idle()
            assertFalse("a title with none suggested shows a row of them", tagged("similar") || shown("Similar titles"))

            back()
            showing("Back does not come back to the film", "4K HDR10")
            until("the film's page lost its similar titles") { inRow("Copper Sky") }
            assertEquals("Back does not come back to the same place of the film's page", top, rowTop(), 1f)

            // A long press offers a poster's actions; the heart follows the press.
            rule.onAllNodes(suggested("Copper Sky")).onFirst().performTouchInput { longClick() }
            until("a long press on a similar title opens no sheet") { tagged("actions") }
            assertTrue("the sheet does not offer a poster's actions", tagged("action-open") && tagged("action-my-list") && tagged("action-watched"))
            tap("Add to Favorites")
            until("the similar title shows no heart") {
                // Unmerged: the mark is part of its poster's button.
                rule.onAllNodes(hasTestTag("heart") and hasAnyAncestor(hasTestTag("similar")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            until("the server was not told") { server.requests.toList().any { it.startsWith("POST /UserFavoriteItems/$COPPER") } }
            SystemClock.sleep(600)
            screenshot("film-similar-heart")
        }
    }

    @Test
    fun a_series_with_similar_titles_shows_them_and_back_comes_back_to_the_same_place() {
        FakeServer(ROUTES + SIMILAR).use { server ->
            signIn(server)
            tap("Tidewater")
            showing("the series' page never came", "Season 2")
            // The row is the page's last item, composed only once it is near the screen.
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("similar")) }
            idle()
            until("the series' page shows no similar titles") { inRow("Glass Orchard") }
            assertTrue("the row has no heading", shown("Similar titles"))
            SystemClock.sleep(800)
            screenshot("series-similar")
            val top = rowTop()

            rule.onAllNodes(suggested("Glass Orchard")).onFirst().performClick()
            showing("a tap on a similar series does not open its page", ORCHARD_OVERVIEW)
            idle()
            assertFalse("a series with none suggested shows a row of them", tagged("similar") || shown("Similar titles"))

            back()
            showing("Back does not come back to the series", "Tidewater")
            until("the series' page lost its similar titles") { inRow("Glass Orchard") }
            assertEquals("Back does not come back to the same place of the series' page", top, rowTop(), 1f)
            assertTrue("the server was not asked the similar series", server.requests.toList().any { it.contains("/Items/$TIDEWATER/Similar") })
        }
    }

    private companion object {
        const val COPPER_OVERVIEW = "A pilot waits out a storm over the copper hills."
        const val ORCHARD_OVERVIEW = "An orchard of glass, and the family that keeps it."

        /** Similar titles for the film and the series of the test only; none beside the titles they open. */
        val SIMILAR: Map<String, Any> = mapOf(
            "/Items/$HARBOUR/Similar" to items(film(COPPER, "Copper Sky", 1987), film(AMBER, "Amber Fields", 2011)),
            "/Items/$TIDEWATER/Similar" to items(series(ORCHARD, "Glass Orchard", 2023)),
            "/Items/$COPPER" to film(COPPER, "Copper Sky", 1987, ""","Overview":"$COPPER_OVERVIEW","People":[]"""),
            "/Items/$COPPER/Similar" to items(),
            "/UserFavoriteItems/$COPPER" to """{"IsFavorite":true,"PlaybackPositionTicks":0}""",
            "/Items/$ORCHARD" to
                """{"Id":"$ORCHARD","Name":"Glass Orchard","Type":"Series","ProductionYear":2023,"Overview":"$ORCHARD_OVERVIEW","ImageTags":{"Primary":"p-$ORCHARD"},"BackdropImageTags":["b-$ORCHARD"],"People":[]}""",
            "/Items/$ORCHARD/Similar" to items(),
            "/Shows/$ORCHARD/Seasons" to items(),
            "/Shows/NextUp?SeriesId=$ORCHARD" to items(),
        )
    }
}
