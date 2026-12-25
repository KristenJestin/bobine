package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.CountDownLatch
import org.bobine.core.LibrarySort
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
import org.bobine.core.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the browsing screens show, against a fake core signed in with invented data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowseTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    @Before
    fun signIn() {
        LibraryAsks.forget()
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    private fun <T> ready(load: Load<T>?): T {
        assertTrue("not loaded: $load", load is Load.Ready)
        return (load as Load.Ready).value
    }

    @Test
    fun home_shows_continue_watching_and_next_up() {
        val model = HomeModel(core, scope, io)
        model.load()
        val rows = homeRows(ready(model.state))
        assertEquals(
            "the rows, in order, the empty ones left out",
            listOf("Continue watching", "Next up", "Recently added in Films"),
            rows.map { it.heading },
        )
        assertEquals(listOf("The Quiet Harbour", "Tidewater"), rows[0].cards.map { it.title })
        assertEquals("an episode says which one it is", "S2 · E1 · Low Water", rows[0].cards[1].caption)
        assertEquals(listOf("Glass Orchard"), rows[1].cards.map { it.title })
        assertEquals("See all of Recently added opens the library", FakeCore.FILMS, rows[2].library)
        assertNull("See all of Continue watching opens its own list", rows[0].library)
    }

    @Test
    fun a_library_shows_its_posters() {
        val model = LibraryModel(core, FakeCore.FILMS, scope, io)
        model.need(0)
        assertEquals("the first page", LibraryModel.PAGE, model.slots.count { it != null })
        assertEquals(130, model.total)
        assertEquals(listOf("The Quiet Harbour", "Amber Fields", "Copper Sky"), model.slots.take(3).map { it?.title })
        model.need(5)
        model.need(60)
        model.need(120)
        assertEquals("every poster, once", 130, model.slots.filterNotNull().map { it.key }.toSet().size)
        assertTrue("a place is still empty", model.slots.all { it != null })
        model.need(130)
        assertEquals("no page is asked twice, nor past the last", listOf("library 0", "library 60", "library 120"), core.asked)
    }

    @Test
    fun a_film_page_shows_its_versions_and_tracks() {
        val model = FilmModel(core, "f1", scope, io)
        model.load()
        val film = ready(model.state)
        assertEquals("The Quiet Harbour", film.title)
        assertEquals("1998 · 1h 50m · PG-13", facts(film.year, film.minutes, film.ageRating))
        assertEquals(listOf("4K HDR10", "1080p"), film.versions.map { it.name })
        assertEquals(listOf(Track("English", "TrueHD 7.1"), Track("French", "AC-3 5.1")), film.versions[model.version].audio)
        assertEquals(listOf(Track("English", "SRT"), Track("French", "PGS · forced")), film.versions[model.version].subtitles)
        model.version = 1
        assertEquals("the tracks of the version chosen", listOf(Track("English", "AAC 2.0")), film.versions[model.version].audio)
        assertEquals(listOf("Tomas Brell", "Lena Sato"), film.cast.map { it.name })
    }

    @Test
    fun a_failed_refresh_ends_the_same_way() {
        val model = HomeModel(core, scope, io)
        model.load()
        val shown = homeRows(ready(model.state))
        core.homeFails = "The server did not answer."
        model.refresh(pull = true)
        assertFalse("the pull's mark ends as with an answer", model.pulled)
        assertEquals("the page keeps what it showed", shown, homeRows(ready(model.state)))
    }

    @Test
    fun the_film_page_shows_what_the_player_left() {
        val model = FilmModel(core, "f1", scope, io)
        model.load()
        assertEquals(0.18f, ready(model.state).progress)
        // Watched to its end in the player.
        core.filmProgress = null
        core.filmWatched = true
        model.refresh()
        val film = ready(model.state)
        assertTrue("the page still says it is not watched", film.watched)
        assertNull("the page still shows the old progress", film.progress)
    }

    @Test
    fun a_series_page_lists_its_seasons_and_episodes() {
        val model = SeriesModel(core, "s1", scope, io)
        model.load()
        val series = ready(model.state)
        assertEquals(listOf("Season 1", "Season 2"), series.seasons.map { it.name })
        assertEquals("it opens on the season of the next episode", FakeCore.SEASON_2, model.season)
        assertEquals(listOf("Low Water", "Bell Tower"), ready(model.episodes).map { it.title })
        assertEquals("the next episode is the one started", "Low Water", series.next?.title)
        model.choose(FakeCore.SEASON_1)
        assertEquals(listOf("First Light", "Salt"), ready(model.episodes).map { it.title })
        assertTrue(ready(model.episodes).all { it.watched })
    }

    @Test
    fun search_finds_a_title_by_its_name() {
        val model = SearchModel(core, scope, io, pause = 0)
        model.type("harbour")
        val found = ready(model.results)
        assertEquals(listOf("The Quiet Harbour", "Harbour Lights"), found.map { it.title })
        assertEquals(listOf(Opens.Film, Opens.Series), found.map { it.opens })
        model.type("  ")
        assertNull("an empty search shows nothing", model.results)
        assertFalse("an empty search asks nothing", core.asked.contains("search "))
    }

    @Test
    fun a_token_the_server_no_longer_accepts_goes_back_to_the_sign_in() {
        core.signOut()
        val model = HomeModel(core, scope, io)
        model.load()
        val failed = model.state
        assertTrue("$failed", failed is Load.Failed && failed.signedOut)
    }

    @Test
    fun try_again_loads_a_season_that_failed() {
        core.failEpisodesOnce = true
        val model = SeriesModel(core, "s1", scope, io)
        model.load()
        assertTrue("the season did not fail: ${model.episodes}", model.episodes is Load.Failed)
        // What Try again does.
        model.choose(model.season!!)
        assertEquals(listOf("Low Water", "Bell Tower"), ready(model.episodes).map { it.title })
    }

    @Test
    fun a_title_added_while_a_library_is_read_never_breaks_the_grid() {
        core.addedAfterFirstPage = true
        val model = LibraryModel(core, FakeCore.FILMS, scope, io)
        model.need(0)
        model.need(60)
        model.need(120)
        assertEquals("the count follows the server", 131, model.total)
        assertEquals(131, model.slots.size)
        assertTrue("a place is still empty", model.slots.all { it != null })
        assertEquals(listOf("library 0", "library 60", "library 120"), core.asked)
    }

    @Test
    fun more_typing_never_turns_good_results_into_an_error() {
        val threads = CoroutineScope(Dispatchers.Default)
        val model = SearchModel(core, threads, Dispatchers.IO, pause = 0)
        core.searchGate = CountDownLatch(1)
        model.type("harbour")
        waitFor { core.asked.contains("search harbour") }
        // A space, as a keyboard's suggestion adds: the first search is cancelled.
        model.type("harbour ")
        waitFor { model.results is Load.Ready }
        // The first, cancelled search answers last.
        Thread.sleep(500)
        assertEquals(listOf("The Quiet Harbour", "Harbour Lights"), ready(model.results).map { it.title })
    }

    @Test
    fun recently_added_opens_by_date_added() {
        val model = HomeModel(core, scope, io)
        model.load()
        val recent = homeRows(ready(model.state)).single { it.library == FakeCore.FILMS }
        assertEquals("See all of Recently added opens the library by date added", Page.Shelf(FakeCore.FILMS, newest = true), recent.seeAll)
        val page = recent.seeAll as Page.Shelf
        core.asked.clear()
        val library = LibraryModel(core, page.library, scope, io, LibraryAsks.opening(page))
        library.need(0)
        assertEquals("the library is not asked newest first", listOf("library 0 Added"), core.asked)
        assertEquals("the film added last comes first", FakeCore.FILM_CARDS.last().title, library.slots.first()?.title)
        assertEquals(LibrarySort.Added, library.ask.sort)
    }

    @Test
    fun see_all_of_next_up_shows_every_next_episode() {
        val model = HomeModel(core, scope, io)
        model.load()
        val next = homeRows(ready(model.state)).single { it.heading == "Next up" }
        assertEquals(Page.All(Row.NextUp), next.seeAll)
        val all = RowModel(core, Row.NextUp, scope, io)
        all.load()
        assertEquals("See all shows only the Home's row", FakeCore.NEXT_UP.map { it.key }, ready(all.state).map { it.key })
    }

    @Test
    fun a_new_search_starts_at_the_top() {
        val model = SearchModel(core, scope, io, pause = 0)
        model.type("invented")
        assertEquals(127, ready(model.results).size)
        model.grid.requestScrollToItem(60)
        model.type("invented film 12")
        ready(model.results)
        assertEquals("a new search keeps the last one's scroll", 0, model.grid.firstVisibleItemIndex)
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(20)
    }
}
