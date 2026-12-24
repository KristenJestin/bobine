package org.bobine.app

import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bobine.core.Account
import org.bobine.core.LibraryAsk
import org.bobine.core.LibrarySort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The bottom bar's places (#238), each with its own pages, without a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlacesTest {
    /** Places whose pages are the pages themselves: each place opens on its first page. */
    private fun places(start: Place = Place.Home) = Places<Page>(start, { it }) { BackStack(it.first) }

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
    }

    @Test
    fun the_bar_holds_the_home_the_search_and_the_favorites() {
        assertEquals("the bar is not of three", listOf("Home", "Search", "Favorites"), Place.entries.map { it.label })
    }

    @Test
    fun downloads_open_from_the_menu_and_back_returns_to_the_home() {
        val places = places()
        places.tap(Place.Search)
        places.openDownloads { Page.Downloads }
        assertEquals("the Downloads open in another place than the Home", Place.Home, places.current)
        assertEquals("the Downloads are not over the Home", listOf(Page.Home, Page.Downloads), places.shown())
        places.openDownloads { Page.Downloads }
        assertEquals("the Downloads opened twice", listOf(Page.Home, Page.Downloads), places.shown())
        assertTrue(places.canGoBack)
        places.back()
        assertEquals("Back from the Downloads does not return to the Home", listOf<Page>(Page.Home), places.shown())
        assertEquals(Place.Home, places.current)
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
        assertTrue("back from the Favorites' first page leaves the app", places.canGoBack)
        places.back()
        assertEquals("back from the Favorites' first page does not go to the Home", Place.Home, places.current)
        assertFalse("back from the Home's first page does not leave the app", places.canGoBack)
    }

    @Test
    fun the_places_survive_the_app_being_closed_by_the_system() {
        val ask = LibraryAsk(sort = LibrarySort.Rating, unwatched = true)
        val kept = placesOf(
            savedPlaces(
                Place.Search,
                mapOf(
                    Place.Home to listOf(Kept(Page.Home), Kept(Page.Shelf(FakeCore.FILMS), ask), Kept(Page.Downloads)),
                    Place.Search to listOf(Kept(Page.Search), Kept(Page.Film("f1"))),
                    Place.Lists to listOf(Kept(Page.Lists), Kept(Page.Playlists)),
                ),
            ),
        )
        assertEquals("the place shown is lost", Place.Search, kept?.current)
        assertEquals(listOf(Page.Home, Page.Shelf(FakeCore.FILMS), Page.Downloads), kept?.pages?.get(Place.Home)?.map { it.page })
        assertEquals("a grid's order is lost", ask, kept?.pages?.get(Place.Home)?.get(1)?.ask)
        assertEquals(listOf(Page.Search, Page.Film("f1")), kept?.pages?.get(Place.Search)?.map { it.page })
        assertEquals(listOf(Page.Lists, Page.Playlists), kept?.pages?.get(Place.Lists)?.map { it.page })
    }

    @Test
    fun the_app_killed_while_the_downloads_showed_opens_on_a_page_that_exists() {
        // Kept by the version before (#238), when the Downloads were a place of the bar.
        val before = Bundle().apply {
            putString("current", "Downloads")
            putBundle("place:Home", saved(listOf(Kept(Page.Home), Kept(Page.Film("f1")))))
            putBundle("place:Downloads", saved(listOf(Kept(Page.Downloads))))
        }
        val kept = placesOf(before)
        assertEquals("the app does not open on the Home", Place.Home, kept?.current)
        assertEquals(
            "the Downloads are not over the Home's pages",
            listOf(Page.Home, Page.Film("f1"), Page.Downloads),
            kept?.pages?.get(Place.Home)?.map { it.page },
        )
        // Opened with them: the Downloads show, Back goes to the page under.
        val places = Places<Page>(kept!!.current, { it }) { place -> BackStack(place.first, kept.pages[place].orEmpty().drop(1).map { it.page }) }
        assertEquals(Page.Downloads, places.shown().last())
        places.back()
        assertEquals(Page.Film("f1"), places.shown().last())
    }

    @Test
    fun back_after_the_app_was_closed_by_the_system_goes_to_the_page_under() {
        // The Home brought back on a film's page: nothing is made before it shows (the server may
        // be out of reach), and once shown, Back goes to the page under.
        val places = Places<Page>(Place.Home, { it }) { place ->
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
    fun a_downloads_notification_opens_the_downloads() {
        val context = RuntimeEnvironment.getApplication()
        val tap = DownloadNotices(context).notification(null).contentIntent
        assertNotNull("a tap on the notification opens nothing", tap)
        val intent = shadowOf(tap!!).savedIntent
        assertTrue("the notification does not open the Downloads", DownloadsTap.opens(intent))
        assertEquals(MainActivity::class.java.name, intent.component?.className)
    }

    @Test
    fun the_server_back_by_itself_leaves_the_place_as_it_is() {
        assertFalse("the retry every few seconds throws the downloads to the Home", homeOnReturn(asked = false, showedDownloads = true, offline = false))
        assertTrue("the server answering while the start waited does not show the Home", homeOnReturn(asked = true, showedDownloads = true, offline = false))
        assertFalse(homeOnReturn(asked = true, showedDownloads = true, offline = true))
    }

    @Test
    fun the_server_answering_a_start_that_showed_the_home_kept_leaves_the_place_as_it_is() {
        // The start showed the Home kept while it asked (#324): the place the saved state brought back stays.
        assertFalse("the place restored is thrown away", homeOnReturn(asked = true, showedDownloads = false, offline = false))

        // The viewer went to the search and opened a film while the start still asked: they stay there.
        val places = places()
        places.go(Place.Search)
        places.stack().push(Page.Film("f1"))
        if (homeOnReturn(asked = true, showedDownloads = false, offline = false)) places.backOnline()
        assertEquals(Place.Search, places.current)
        assertEquals(Page.Film("f1"), places.stack().entries.last())
    }

    @Test
    fun with_no_server_the_app_opens_on_the_downloads_and_back_shows_the_home_saying_why() {
        // Opened with no server: the Home, the Downloads over it, wherever the app was.
        val places = places(Place.Search)
        places.openDownloads { Page.Downloads }
        assertEquals(Place.Home, places.current)
        assertEquals(listOf(Page.Home, Page.Downloads), places.shown())
        assertFalse("the Downloads need the server", places.unreachable(offline = true))
        places.back()
        assertTrue("the Home does not say the server cannot be reached", places.unreachable(offline = true))
        places.tap(Place.Lists)
        assertTrue("the Favorites do not say the server cannot be reached", places.unreachable(offline = true))
        // The Home's Downloads button goes back there.
        places.openDownloads { Page.Downloads }
        assertEquals(listOf(Page.Home, Page.Downloads), places.shown())
        // The server answers: the rest is as before, the Home.
        places.backOnline()
        assertEquals(Place.Home, places.current)
        assertEquals("the Downloads opened for want of a server stay", listOf<Page>(Page.Home), places.shown())
        assertFalse(places.unreachable(offline = false))

        // The start lands signed in, offline: the bar is there, the Home says the server cannot be reached.
        val account = Account("Lighthouse", USER)
        val downloads = FakeDownloads().apply { answers = false }
        val landed = runBlocking { landing(account, downloads, Dispatchers.Unconfined) {} }
        assertEquals(Gate.SignedIn(account, offline = true), landed)
        downloads.answers = true
        assertEquals(Gate.SignedIn(account), runBlocking { landing(account, downloads, Dispatchers.Unconfined) {} })
    }
}
