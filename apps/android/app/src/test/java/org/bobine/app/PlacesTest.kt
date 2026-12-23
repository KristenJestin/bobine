package org.bobine.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bobine.core.Account
import org.bobine.core.LibraryAsk
import org.bobine.core.LibrarySort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The bottom bar's places (#238), each with its own pages, without a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlacesTest {
    /** Places whose pages are the pages themselves: each place opens on its first page. */
    private fun places(start: Place = Place.Home) = Places<Page>(start) { BackStack(it.first) }

    private fun Places<Page>.shown(): List<Page> = stack().entries

    @Test
    fun the_bar_goes_from_one_place_to_another_and_each_keeps_its_pages() {
        val places = places()
        places.stack().push(Page.Film("f1"))
        places.tap(Place.Search)
        assertEquals(Place.Search, places.current)
        assertEquals("a place opens on its first page", listOf<Page>(Page.Search), places.shown())
        places.stack().push(Page.Series("s1"))

        places.tap(Place.Home)
        assertEquals("the Home lost its page", listOf(Page.Home, Page.Film("f1")), places.shown())
        places.tap(Place.Search)
        assertEquals("the search lost its page", listOf(Page.Search, Page.Series("s1")), places.shown())
        assertNull("a place never shown is made", places.opened(Place.Lists))
        places.tap(Place.Downloads)
        assertEquals(listOf<Page>(Page.Downloads), places.shown())
    }

    @Test
    fun a_second_tap_on_a_place_goes_back_to_its_first_page() {
        val places = places()
        places.stack().push(Page.Shelf(FakeCore.FILMS))
        places.stack().push(Page.Film("f1"))
        places.tap(Place.Home)
        assertEquals("a second tap does not go back to the first page", listOf<Page>(Page.Home), places.shown())
        assertEquals("the first page is asked to go to its top before it is there", 0, places.tops)
        // Then, at its first page, to its top.
        places.tap(Place.Home)
        assertEquals(1, places.tops)
        assertEquals(listOf<Page>(Page.Home), places.shown())
    }

    @Test
    fun back_from_a_place_goes_to_the_home_before_leaving_the_app() {
        val places = places()
        places.tap(Place.Lists)
        places.stack().push(Page.Playlist("p1", "Rainy Sundays"))
        assertTrue(places.canGoBack)
        places.back()
        assertEquals("back goes to the page under", Place.Lists, places.current)
        assertEquals(listOf<Page>(Page.Lists), places.shown())
        assertTrue("back from My list's first page leaves the app", places.canGoBack)
        places.back()
        assertEquals("back from My list's first page does not go to the Home", Place.Home, places.current)
        assertFalse("back from the Home's first page does not leave the app", places.canGoBack)
    }

    @Test
    fun the_places_survive_the_app_being_closed_by_the_system() {
        val ask = LibraryAsk(sort = LibrarySort.Rating, unwatched = true)
        val kept = placesOf(
            savedPlaces(
                Place.Search,
                mapOf(
                    Place.Home to listOf(Kept(Page.Home), Kept(Page.Shelf(FakeCore.FILMS), ask)),
                    Place.Search to listOf(Kept(Page.Search), Kept(Page.Film("f1"))),
                    Place.Downloads to listOf(Kept(Page.Downloads)),
                ),
            ),
        )
        assertEquals("the place shown is lost", Place.Search, kept?.current)
        assertEquals(listOf(Page.Home, Page.Shelf(FakeCore.FILMS)), kept?.pages?.get(Place.Home)?.map { it.page })
        assertEquals("a grid's order is lost", ask, kept?.pages?.get(Place.Home)?.get(1)?.ask)
        assertEquals(listOf(Page.Search, Page.Film("f1")), kept?.pages?.get(Place.Search)?.map { it.page })
        assertEquals(listOf<Page>(Page.Downloads), kept?.pages?.get(Place.Downloads)?.map { it.page })
        assertNull("a place never shown is kept", kept?.pages?.get(Place.Lists))
        assertEquals("the place kept is not where the app opens", Place.Search, startingPlace(offline = false, kept = kept?.current))
    }

    @Test
    fun back_after_the_app_was_closed_by_the_system_goes_to_the_page_under() {
        // The Home brought back on a film's page: nothing is made before it shows (the server may
        // be out of reach), and once shown, Back goes to the page under.
        val places = Places<Page>(Place.Home) { place ->
            if (place == Place.Home) BackStack(Page.Home, listOf(Page.Film("f1"))) else BackStack(place.first)
        }
        assertFalse("Back asked for pages not shown yet", places.canGoBack)
        assertNull("the Home's pages were made before they showed", places.opened(Place.Home))
        assertEquals(listOf(Page.Home, Page.Film("f1")), places.shown())
        assertTrue("Back leaves the app from a page the saved state brought back", places.canGoBack)
        places.back()
        assertEquals(listOf<Page>(Page.Home), places.shown())
        assertFalse("Back from the Home's first page stays in the app", places.canGoBack)
    }

    @Test
    fun the_server_back_by_itself_leaves_the_place_as_it_is() {
        assertFalse("the retry every few seconds throws the downloads to the Home", homeOnReturn(asked = false, offline = false))
        assertTrue("the server answering while the start waited does not show the Home", homeOnReturn(asked = true, offline = false))
        assertFalse(homeOnReturn(asked = true, offline = true))
    }

    @Test
    fun with_no_server_the_bar_shows_downloads_and_the_home_says_why() {
        assertEquals(Place.Downloads, startingPlace(offline = true, kept = null))
        assertEquals("offline, the app opens on the downloads wherever it was", Place.Downloads, startingPlace(offline = true, kept = Place.Search))
        assertEquals(Place.Home, startingPlace(offline = false, kept = null))

        // The start lands signed in, offline: the bar is there, the Home says the server cannot be reached.
        val account = Account("Lighthouse", USER)
        val downloads = FakeDownloads().apply { answers = false }
        val landed = runBlocking { landing(account, downloads, Dispatchers.Unconfined) {} }
        assertEquals(Gate.SignedIn(account, offline = true), landed)
        downloads.answers = true
        assertEquals(Gate.SignedIn(account), runBlocking { landing(account, downloads, Dispatchers.Unconfined) {} })
    }
}
