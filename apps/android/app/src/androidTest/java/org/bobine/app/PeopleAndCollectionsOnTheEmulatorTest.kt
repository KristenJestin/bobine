package org.bobine.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.png
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.series
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * People and collections (#240) in the real app, over the real Rust core and a fake server inside
 * the test (invented titles): a face opens its person's page, a film shows its collection's row,
 * whose heading opens the collection, a genre's pill opens the grid on it, and the Home's Collections pill opens the grid of them all.
 * The pages come back after the system closed the app. A screenshot of each.
 */
class PeopleAndCollectionsOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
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
    fun a_face_a_collection_and_the_collections_open_their_pages() {
        FakeServer(ROUTES + PEOPLE_AND_COLLECTIONS).use { server ->
            signIn(server)
            assertTrue("the Home's libraries do not end with Collections", waitUntil { tagged("collections") })
            val home = screenshot("home")

            tap("The Quiet Harbour")
            assertTrue("the film's page never came", waitFor("4K HDR10"))
            assertTrue("the film shows no row of its collection", waitUntil { tagged("in-collection") })
            rule.onNodeWithTag("in-collection").performScrollTo()
            assertTrue("the row does not show the collection's other films", waitFor("Return to the Harbour"))
            val film = screenshotAfter("film-collection", home)

            tap("In this collection")
            assertTrue("the collection's page never came", waitFor("A lighthouse, a return, and the lights that follow."))
            assertTrue("the collection's page shows no film", shown("Harbour Lights"))
            val collection = screenshotAfter("collection", film)
            back()

            assertTrue("Back from the collection does not go to the film", waitFor("4K HDR10"))
            runCatching { rule.onAllNodes(hasText("Tomas Brell")).onFirst().performScrollTo() }
            tap("Tomas Brell")
            assertTrue("a tap on a face opens no page", waitUntil { tagged("person-name") })
            assertTrue("the person's page shows no film", waitFor("Northbound"))
            assertTrue("the person's page shows no series", shown("Tidewater") && shown("Series"))
            val person = screenshotAfter("person", collection)

            // As after the system closed the app: the person's page is made again from the saved state.
            rule.activityRule.scenario.recreate()
            assertTrue("the person's page does not come back", waitFor("Northbound") && shown("Tomas Brell"))
            screenshotAfter("person-again", person)
            back()
            assertTrue("Back from the person does not go to the film", waitFor("4K HDR10"))

            runCatching { rule.onNodeWithTag("directors").performScrollTo() }
            tap("Ines Varga")
            assertTrue("the director's name opens no page", waitUntil { tagged("person-name") } && waitFor("Northbound"))
            back()

            // A genre's pill opens the films' grid on that genre alone, titled with it.
            assertTrue("Back from the director does not go to the film", waitFor("4K HDR10"))
            runCatching { rule.onNodeWithTag("genres").performScrollTo() }
            tap("Drama")
            assertTrue(
                "a genre's pill does not ask the grid on that genre",
                waitUntil { server.requests.toList().any { it.contains("ParentId=$FILMS", true) && it.contains("enres=Drama") } },
            )
            assertTrue("the genre's grid shows no film", waitFor("Copper Sky"))
            screenshotAfter("genre", person)
            back()
            back()

            assertTrue("Back does not go to the Home", waitFor("Continue watching"))
            rule.onNodeWithTag("collections").performClick()
            assertTrue("the grid of collections never came", waitFor("Harbour Trilogy") && shown("Lone Wolves"))
            assertTrue("a collection's count of films is not shown", shown("3 films"))
            // Lone Wolves has no picture: its first film's is asked, after the grid shows.
            assertTrue(
                "a collection with no picture does not wear its first film's poster",
                waitUntil { server.requests.toList().any { it.contains("/Items/$GREY_WOLF/Images/Primary") } },
            )
            screenshotAfter("collections", person)
        }
    }

    companion object {
        const val TRILOGY = "b0000000000000000000000000000001"
        const val LONE_WOLVES = "b0000000000000000000000000000002"
        const val RETURN = "f0000000000000000000000000000006"
        const val LIGHTS_FILM = "f0000000000000000000000000000007"
        const val NORTHBOUND = "f0000000000000000000000000000004"
        const val GREY_WOLF = "f00000000000000000000000000000a1"
        const val TOMAS = "90000000000000000000000000000002"

        val PEOPLE_AND_COLLECTIONS: Map<String, Any> = mapOf(
            // Tomas Brell has a photo.
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replace(""""Role":"Keeper","Type":"Actor"}""", """"Role":"Keeper","Type":"Actor","PrimaryImageTag":"ph-tb"}"""),
            "/Items?PersonIds=*" to items(
                film(HARBOUR, "The Quiet Harbour", 1998),
                film(NORTHBOUND, "Northbound", 2019),
                series(TIDEWATER, "Tidewater", 2021),
            ),
            "/Items?IncludeItemTypes=BoxSet" to items(
                """{"Id":"$TRILOGY","Name":"Harbour Trilogy","Type":"BoxSet","ChildCount":3,"ImageTags":{"Primary":"p-$TRILOGY"}}""",
                """{"Id":"$LONE_WOLVES","Name":"Lone Wolves","Type":"BoxSet"}""",
            ),
            "/Items?ParentId=$TRILOGY" to items(
                film(HARBOUR, "The Quiet Harbour", 1998),
                film(RETURN, "Return to the Harbour", 2002),
                film(LIGHTS_FILM, "Harbour Lights", 2006),
            ),
            "/Items?ParentId=$LONE_WOLVES" to items(film(GREY_WOLF, "Grey Wolf", 2011)),
            "/Items/$TRILOGY" to
                """{"Id":"$TRILOGY","Name":"Harbour Trilogy","Type":"BoxSet","Overview":"A lighthouse, a return, and the lights that follow.","ImageTags":{"Primary":"p-$TRILOGY"},"BackdropImageTags":["b-$TRILOGY"]}""",
            "/Items/$TOMAS/Images/Primary" to png(20f, 300, 300),
        ) + listOf(TRILOGY, RETURN, LIGHTS_FILM, NORTHBOUND, GREY_WOLF).flatMapIndexed { at, id ->
            listOf(
                "/Items/$id/Images/Primary" to png(80f + at * 45f),
                "/Items/$id/Images/Backdrop" to png(80f + at * 45f, 720, 405),
            )
        }
    }
}
