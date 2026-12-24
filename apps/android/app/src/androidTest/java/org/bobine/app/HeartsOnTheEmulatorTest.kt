package org.bobine.app

import android.os.SystemClock
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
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
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.BELL_TOWER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.COPPER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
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
 * A favourite's heart on its picture, and an episode made a favourite (#327), in the real app over
 * the real Rust core and a fake server inside the test (the browsing test's invented titles): the
 * hearts of the Home, a library and a series' page; an episode added by its long press, found in
 * Favorites › Episodes, and removed there. A screenshot of each.
 */
class HeartsOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun longPress(text: String) = rule.onAllNodes(hasText(text, substring = true)).onFirst().performTouchInput { longClick() }

    /** Whether the server was sent [line] (`POST /UserFavoriteItems/<id>`), waiting for it. */
    private fun sent(server: FakeServer, line: String) = waitUntil { server.requests.toList().any { it.startsWith("$line?") || it.startsWith("$line ") } }

    /** How many hearts show, under [within] when it is given. */
    private fun hearts(within: SemanticsMatcher? = null): Int {
        val heart = within?.let { hasTestTag("heart") and hasAnyAncestor(it) } ?: hasTestTag("heart")
        return rule.onAllNodes(heart, useUnmergedTree = true).fetchSemanticsNodes().size
    }

    /** How many cards of the Favorites' grid say [text]. */
    private fun inGrid(text: String) =
        rule.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("my-list-grid"))).fetchSemanticsNodes().size

    /** Whether the title [text] is said with `Favorite`, as a screen reader reads its card or its picture. */
    private fun saidFavorite(text: String) =
        rule.onAllNodes((hasText(text, substring = true) or hasContentDescription(text, substring = true)) and hasContentDescription("Favorite"))
            .fetchSemanticsNodes().isNotEmpty()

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

    @Test
    fun favourites_show_their_heart_and_an_episode_is_one() {
        // The server's list: Amber Fields and Low Water, then Bell Tower once the app put it in and
        // until it took it out, as the requests it was sent say.
        lateinit var server: FakeServer
        fun bellListed(): Boolean = server.requests.toList()
            .lastOrNull { it.contains("/UserFavoriteItems/$BELL_TOWER_ID") }
            ?.startsWith("POST") == true
        val routes = ROUTES + mapOf(
            "/UserItems/Resume" to items(film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"PlaybackPositionTicks":12000000000,"Played":false}"""), LOW_WATER_FAVOURITE),
            "/Items/Latest?ParentId=$FILMS" to "[${film(HARBOUR, "The Quiet Harbour", 1998)},$AMBER_FAVOURITE,${film(COPPER, "Copper Sky", 1987)}]",
            "/Items?ParentId=$FILMS" to items(AMBER_FAVOURITE, film(COPPER, "Copper Sky", 1987), film(HARBOUR, "The Quiet Harbour", 1998)),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(LOW_WATER_FAVOURITE, BELL_TOWER),
            "/Items?Filters=IsFavorite" to { items(*listOfNotNull(BELL_FAVOURITE.takeIf { bellListed() }, LOW_WATER_FAVOURITE, AMBER_FAVOURITE).toTypedArray()) },
            "/UserFavoriteItems/$BELL_TOWER_ID" to """{"IsFavorite":true,"PlaybackPositionTicks":0}""",
        )
        server = FakeServer(routes, token = TOKEN)
        server.use {
            signIn(server)

            // The Home: the episode in progress wears its own heart, a film of Recently added its.
            assertTrue("the Home shows no heart", waitUntil { hearts() >= 1 })
            assertTrue("the episode's wide card does not say Favorite", saidFavorite("Tidewater"))
            // The episode's card whole on the screen, its heart with it.
            runCatching { rule.onNodeWithTag("wide-picture-$LOW_WATER_ID").performScrollTo() }
            SystemClock.sleep(800)
            screenshot("hearts-home")
            // Below the Favorites' row, whose Amber Fields wears none: the films' row of Recently added.
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.library(FILMS)}")) }
            assertTrue("Amber Fields is not said a Favorite", waitUntil(5_000) { saidFavorite("Amber Fields") })
            assertTrue("Copper Sky is said a Favorite", !saidFavorite("Copper Sky"))
            SystemClock.sleep(600)
            screenshot("hearts-home-recently-added")
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.MY_LIST}")) }
            if (tagged("row-${Slots.MY_LIST}")) {
                assertEquals("the Favorites' row shows hearts", 0, hearts(hasTestTag("row-${Slots.MY_LIST}")))
                SystemClock.sleep(600)
                screenshot("hearts-home-favorites-row")
            }

            // A library.
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasTestTag("library-Films")) }
            rule.onNodeWithTag("library-Films").performClick()
            assertTrue("the library never showed", waitFor("Copper Sky"))
            assertTrue("the library shows no heart", waitUntil { saidFavorite("Amber Fields") })
            assertTrue("a title not in the Favorites shows a heart", !saidFavorite("Copper Sky"))
            SystemClock.sleep(800)
            screenshot("hearts-library")
            back()

            // A series' page: its favourite episode wears its heart, the other none.
            assertTrue(waitForTag("home"))
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasTestTag("row-${Slots.CONTINUE_WATCHING}")) }
            assertTrue(waitFor("Continue watching"))
            tap("Tidewater")
            assertTrue("the series' page never showed", waitFor("Season 2"))
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasText("Bell Tower", substring = true)) }
            assertTrue("Low Water has no heart", waitUntil { saidFavorite("Low Water") })
            assertTrue("Bell Tower has a heart", !saidFavorite("Bell Tower"))
            SystemClock.sleep(800)
            screenshot("hearts-series")

            // An episode made a favourite by its long press: its heart at once, the server told.
            longPress("2. Bell Tower")
            assertTrue("a long press on an episode opened no sheet", waitForTag("actions"))
            assertTrue("the episode's sheet offers no Favorites", shown("Add to Favorites"))
            SystemClock.sleep(600)
            screenshot("episode-sheet-favorites")
            tap("Add to Favorites")
            assertTrue("Bell Tower shows no heart", waitUntil(5_000) { saidFavorite("Bell Tower") })
            assertTrue("the server was not told", sent(server, "POST /UserFavoriteItems/$BELL_TOWER_ID"))
            SystemClock.sleep(600)
            screenshot("episode-added")

            // Favorites › Episodes holds it: its series' poster and name, its place and title.
            assertTrue("the bar has no Favorites", waitForTag("place-lists"))
            rule.onNodeWithTag("place-lists").performClick()
            assertTrue("the parts never showed", waitForTag("part-Episodes"))
            rule.onNodeWithTag("part-Episodes").performClick()
            assertTrue("Episodes does not hold Bell Tower", waitFor("S2 · E2 · Bell Tower"))
            assertEquals("Episodes shows a film", 0, inGrid("Amber Fields"))
            assertEquals("the Favorites show hearts", 0, hearts(hasTestTag("my-list-grid")))
            SystemClock.sleep(800)
            screenshot("favorites-episodes")

            // A press opens its series on its season.
            tap("S2 · E2 · Bell Tower")
            assertTrue("the press opened no series on Season 2", waitFor("Season 2") && waitFor("Bell Tower") && tagged("series"))
            back()
            assertTrue(waitFor("S2 · E2 · Bell Tower"))

            // Removed there by its long press.
            longPress("S2 · E2 · Bell Tower")
            assertTrue("a long press on the episode's card opened no sheet", waitForTag("actions"))
            tap("Remove from Favorites")
            assertTrue("Bell Tower stays", waitUntil(5_000) { inGrid("Bell Tower") == 0 })
            assertTrue("the server was not told", sent(server, "DELETE /UserFavoriteItems/$BELL_TOWER_ID"))
            assertTrue("Low Water left too", inGrid("Low Water") == 1)
            SystemClock.sleep(800)
            screenshot("episode-removed")
        }
    }

    private companion object {
        const val BELL_TOWER_ID = "e0000000000000000000000000000022"
        const val LOW_WATER_ID = "e0000000000000000000000000000021"

        /** [json] of an item, marked a favourite of the user. */
        fun favourite(json: String) = if ("\"UserData\":{" in json) {
            json.replace("\"UserData\":{", "\"UserData\":{\"IsFavorite\":true,")
        } else {
            json.removeSuffix("}") + ""","UserData":{"IsFavorite":true,"Played":false}}"""
        }

        val AMBER_FAVOURITE = favourite(film(AMBER, "Amber Fields", 2011))
        val LOW_WATER_FAVOURITE = favourite(LOW_WATER)
        val BELL_FAVOURITE = favourite(BELL_TOWER)
    }
}
