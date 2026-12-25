package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.LibraryAsk
import org.bobine.core.LibrarySort
import org.bobine.core.SealedTokens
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

/** A library's sort, filters and alphabet (#239), against the fake core: the server applies them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibraryTest {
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

    private fun films(ask: LibraryAsk = LibraryAsk()) = LibraryModel(core, FakeCore.FILMS, scope, io, ask).apply { need(0) }

    private fun series(ask: LibraryAsk = LibraryAsk()) = LibraryModel(core, FakeCore.SERIES, scope, io, ask).apply { need(0) }

    /** Where the phone keeps each library's sort (#397), empty at each test's start. */
    private val sorts = context.getSharedPreferences(LibraryAsks.NAME, Context.MODE_PRIVATE)

    /** The app, given the sorts the phone keeps before any library opens. */
    private fun keepingSorts() {
        sorts.edit().clear().commit()
        LibraryAsks.use(sorts)
    }

    /** The app closed and started again: what it held in memory is gone, the phone's preferences stay. */
    private fun startAgain() {
        LibraryAsks.closed()
        LibraryAsks.use(context.getSharedPreferences(LibraryAsks.NAME, Context.MODE_PRIVATE))
    }

    private fun opening(page: Page.Shelf) = LibraryAsks.opening(page)

    private fun shown(model: LibraryModel) = model.slots.filterNotNull()

    @Test
    fun a_library_opens_by_title() {
        assertEquals(LibraryAsk(), LibraryAsks.opening(Page.Shelf(FakeCore.FILMS)))
        val model = films()
        assertEquals(listOf("library 0"), core.asked)
        assertFalse(model.ask.narrowed)
    }

    @Test
    fun the_order_opens_from_its_icon_and_the_line_says_it() {
        // The line under the tools (#301), the same words as My list's.
        assertEquals(
            listOf("Last added first", "Title, A to Z", "Newest first", "Best rated first"),
            LibrarySort.entries.map { it.line },
        )
        assertEquals(ListSort.Title.line, LibrarySort.Title.line)
        assertEquals(ListSort.Added.line, LibrarySort.Added.line)
    }

    @Test
    fun sorting_by_rating_asks_the_server_the_best_rated_first() {
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Rating))
        assertEquals("library 0 Rating", core.asked.last())
        val best = FakeCore.FILM_CARDS.sortedByDescending(FakeCore::ratingOf).take(3)
        assertEquals(best.map { it.key }, shown(model).take(3).map { it.key })
        assertEquals("a new order starts at the top", 0, model.target)
    }

    @Test
    fun a_genre_and_a_decade_narrow_the_whole_library() {
        val model = films()
        model.change(model.ask.copy(genre = "Drama", decade = 1990))
        assertEquals("library 0 Drama 1990s", core.asked.last())
        // Ten dramas of the nineties in the whole library, most of them past the first page.
        assertEquals(10, model.total)
        assertEquals(10, shown(model).size)
        assertTrue(shown(model).all { FakeCore.genreOf(it) == "Drama" && FakeCore.yearOf(it) in 1990..1999 })
        assertTrue(model.ask.narrowed)
    }

    @Test
    fun unwatched_only_leaves_out_what_was_watched() {
        val model = films()
        model.change(model.ask.copy(unwatched = true))
        assertEquals("library 0 unwatched", core.asked.last())
        assertEquals("every fifth film was watched", 104, model.total)
        assertTrue(shown(model).none(FakeCore::watched))
    }

    @Test
    fun clearing_the_filters_shows_the_library_again() {
        val model = films(LibraryAsk(sort = LibrarySort.Year))
        model.change(model.ask.copy(genre = "Drama", unwatched = true))
        model.clear()
        assertEquals("the order stays", LibraryAsk(sort = LibrarySort.Year), model.ask)
        assertEquals("library 0 Year", core.asked.last())
        assertEquals(130, model.total)
    }

    @Test
    fun nothing_matches_a_filter_no_title_passes() {
        val model = films()
        model.change(model.ask.copy(genre = "Western"))
        assertEquals(0, model.total)
        assertTrue(model.slots.isEmpty())
        assertTrue("the screen offers Clear", model.ask.narrowed)
    }

    @Test
    fun a_letter_jumps_to_its_first_title_even_on_a_page_not_loaded_yet() {
        val model = films()
        model.jump('P')
        assertEquals("library 0 letter P", core.asked.last())
        assertEquals("the grid goes to the letter", 75, model.target)
        assertEquals(FakeCore.FILM_CARDS[75].key, model.slots[75]?.key)
        assertNull("nothing is asked between the first page and the letter", model.slots[70])
        model.arrived()
        assertNull(model.target)
        // Scrolling up from the letter asks what is missing above it.
        model.need(70)
        assertEquals("library 60", core.asked.last())
        assertTrue(model.slots.all { it != null })
        model.jump('#')
        assertEquals(0, model.target)
    }

    @Test
    fun the_choices_of_a_library_are_kept_when_one_comes_back_to_it() {
        val first = films()
        first.change(first.ask.copy(sort = LibrarySort.Rating, unwatched = true))
        val again = films(LibraryAsks.opening(Page.Shelf(FakeCore.FILMS)))
        assertEquals(LibraryAsk(sort = LibrarySort.Rating, unwatched = true), again.ask)
        assertEquals("another library opens by title", LibraryAsk(), LibraryAsks.opening(Page.Shelf(FakeCore.SERIES)))

        // And in the saved state, when the system closed the app.
        val ask = LibraryAsk(sort = LibrarySort.Rating, unwatched = true, genre = "Drama", decade = 1990)
        val restored = pagesOf(saved(listOf(Kept(Page.Home), Kept(Page.Shelf(FakeCore.FILMS, newest = true), ask))))
        assertEquals(listOf(Page.Home, Page.Shelf(FakeCore.FILMS, newest = true)), restored.map { it.page })
        assertEquals(ask, restored[1].ask)
    }

    @Test
    fun a_library_sorted_by_year_opens_by_year_after_the_app_closed() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year))
        startAgain()
        val again = films(opening(Page.Shelf(FakeCore.FILMS)))
        assertEquals("the library does not open by year after a new start", LibrarySort.Year, again.ask.sort)
        assertEquals("the line does not say the kept sort", "Newest first", again.ask.sort.line)
        assertEquals("library 0 Year", core.asked.last())
    }

    @Test
    fun another_library_never_sorted_opens_by_title() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year))
        startAgain()
        assertEquals("a library never sorted does not open by title", LibraryAsk(), opening(Page.Shelf(FakeCore.SERIES)))
    }

    @Test
    fun two_libraries_keep_each_their_own_sort() {
        keepingSorts()
        val first = films()
        first.change(first.ask.copy(sort = LibrarySort.Year))
        val second = series()
        second.change(second.ask.copy(sort = LibrarySort.Rating))
        startAgain()
        assertEquals("the films lost their sort", LibraryAsk(sort = LibrarySort.Year), opening(Page.Shelf(FakeCore.FILMS)))
        assertEquals("the series lost theirs", LibraryAsk(sort = LibrarySort.Rating), opening(Page.Shelf(FakeCore.SERIES)))
    }

    @Test
    fun a_library_put_back_to_title_opens_by_title() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year))
        startAgain()
        val again = films(opening(Page.Shelf(FakeCore.FILMS)))
        assertEquals("the year was not kept", LibrarySort.Year, again.ask.sort)
        again.change(again.ask.copy(sort = LibrarySort.Title))
        startAgain()
        assertEquals("a library put back to Title does not open by Title", LibraryAsk(), opening(Page.Shelf(FakeCore.FILMS)))
    }

    @Test
    fun a_filter_set_is_gone_after_the_app_closed_the_sort_stays() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Rating))
        model.change(model.ask.copy(unwatched = true, genre = "Drama", decade = 1990))
        startAgain()
        assertEquals("the filters outlived the app, or the sort was lost", LibraryAsk(sort = LibrarySort.Rating), opening(Page.Shelf(FakeCore.FILMS)))
    }

    @Test
    fun see_all_of_recently_added_opens_on_the_last_added_and_leaves_the_library_sort() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year))
        startAgain()
        val newest = films(opening(Page.Shelf(FakeCore.FILMS, newest = true)))
        assertEquals("See all does not open on the last added", LibrarySort.Added, newest.ask.sort)
        startAgain()
        assertEquals("See all changed the library's sort", LibraryAsk(sort = LibrarySort.Year), opening(Page.Shelf(FakeCore.FILMS)))
    }

    @Test
    fun a_filter_on_see_all_or_a_genre_page_keeps_not_that_page_order() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year))
        val newest = films(opening(Page.Shelf(FakeCore.FILMS, newest = true)))
        newest.change(newest.ask.copy(unwatched = true))
        val genre = films(opening(Page.Shelf(FakeCore.FILMS, genre = "Drama")))
        genre.change(genre.ask.copy(decade = 1990))
        startAgain()
        assertEquals("a filter on a page of its own order wrote that order as the library's", LibraryAsk(sort = LibrarySort.Year), opening(Page.Shelf(FakeCore.FILMS)))
    }

    @Test
    fun a_kept_sort_this_version_does_not_know_opens_by_title() {
        keepingSorts()
        sorts.edit().putString(FakeCore.FILMS.id, "Popularity").commit()
        startAgain()
        assertEquals("an unknown sort does not read as Title", LibraryAsk(), opening(Page.Shelf(FakeCore.FILMS)))
        assertEquals(LibrarySort.Title, films(opening(Page.Shelf(FakeCore.FILMS))).ask.sort)
    }

    @Test
    fun while_the_app_lives_a_library_comes_back_with_its_filters_and_its_sort() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year, unwatched = true, genre = "Drama"))
        assertEquals(LibraryAsk(sort = LibrarySort.Year, unwatched = true, genre = "Drama"), opening(Page.Shelf(FakeCore.FILMS)))
    }

    @Test
    fun forgetting_leaves_no_kept_sort_behind() {
        keepingSorts()
        val model = films()
        model.change(model.ask.copy(sort = LibrarySort.Year))
        LibraryAsks.forget()
        assertTrue("forget left a kept sort in the preferences", sorts.all.isEmpty())
        startAgain()
        assertEquals("forget left a sort behind", LibraryAsk(), opening(Page.Shelf(FakeCore.FILMS)))
    }

    @Test
    fun a_genre_opens_the_grid_on_that_genre_alone() {
        LibraryAsks.keep(FakeCore.FILMS, LibraryAsk(sort = LibrarySort.Rating, decade = 1990))
        assertEquals(LibraryAsk(genre = "Drama"), LibraryAsks.opening(Page.Shelf(FakeCore.FILMS, genre = "Drama")))
    }

    @Test
    fun the_genres_and_decades_are_asked_once() {
        val model = films()
        model.loadChoices()
        model.loadChoices()
        assertEquals(1, core.asked.count { it == "choices" })
        val choices = (model.choices as Load.Ready).value
        assertEquals(listOf("Drama", "Mystery"), choices.genres)
        assertEquals(2010, choices.decades.first())
    }

    @Test
    fun a_slow_answer_for_the_last_filter_never_replaces_the_new_one() {
        val threads = CoroutineScope(Dispatchers.Default)
        val model = LibraryModel(core, FakeCore.FILMS, threads, Dispatchers.IO)
        model.need(0)
        waitFor { model.total == 130 }
        core.libraryGate = CountDownLatch(1)
        model.change(LibraryAsk(genre = "Drama"))
        waitFor { core.asked.contains("library 0 Drama") }
        model.change(LibraryAsk(decade = 1990))
        waitFor { model.total == 21 }
        // The drama answers last.
        core.libraryGate?.countDown()
        Thread.sleep(500)
        assertEquals(LibraryAsk(decade = 1990), model.ask)
        assertEquals("the nineties are still shown", 21, model.total)
        assertTrue(shown(model).all { FakeCore.yearOf(it) in 1990..1999 })
    }

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("waited 5 s in vain", condition())
    }
}
