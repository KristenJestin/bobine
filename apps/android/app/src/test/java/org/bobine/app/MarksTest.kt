package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
import org.junit.After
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

/** Marking titles (#236): watched or not, in My list or not, against a fake core and invented titles. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MarksTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    /** The server's thread, for a request kept on its way by [FakeCore.markGate]. */
    private val server = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    @After
    fun stop() = server.close()

    private fun <T> ready(load: Load<T>?): T {
        assertTrue("not loaded: $load", load is Load.Ready)
        return (load as Load.Ready).value
    }

    /** Waits for the server's answer, set from its thread. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(10)
        }
    }

    @Test
    fun a_film_marked_as_watched_shows_it_at_once_and_the_server_is_told() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        assertTrue(marks.toggleWatched("f1", listed = false))
        assertTrue("not shown before the server answers", marks.shown("f1", Mark.Watched, false))
        assertTrue(marks.pending("f1", Mark.Watched))
        gate.countDown()
        waitUntil("the server answers") { !marks.pending("f1", Mark.Watched) }
        assertEquals(listOf("watched f1 true"), core.marked.toList())
        assertTrue("taken back after the server took it", marks.shown("f1", Mark.Watched, false))
        assertNull("a failure said", marks.said)
    }

    @Test
    fun a_press_that_fails_goes_back_and_says_so() {
        core.marksFail = true
        val marks = Marks(core, scope, io)
        marks.toggleWatched("f1", listed = false)
        assertFalse("not put back", marks.shown("f1", Mark.Watched, false))
        assertEquals("The server did not answer. Nothing was saved.", marks.said?.line)
        marks.toggleListed("f1", listed = true)
        assertTrue("taken out of My list though the server refused", marks.shown("f1", Mark.MyList, true))
        assertEquals("the second failure is said again", 2, marks.said?.count)
        assertEquals(listOf("watched f1 true", "favourite f1 false"), core.marked.toList())
    }

    @Test
    fun a_second_press_while_the_first_is_on_its_way_asks_nothing() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        assertTrue(marks.toggleListed("f1", listed = false))
        assertFalse("a second press was taken", marks.toggleListed("f1", listed = false))
        assertFalse(marks.toggleListed("f1", listed = false))
        assertTrue("the second press changed what is shown", marks.shown("f1", Mark.MyList, false))
        gate.countDown()
        waitUntil("the server answers") { !marks.pending("f1", Mark.MyList) }
        assertEquals(listOf("favourite f1 true"), core.marked.toList())
        // Once answered, a press asks again.
        assertTrue(marks.toggleListed("f1", listed = false))
        waitUntil("the server answers") { !marks.pending("f1", Mark.MyList) }
        assertEquals(listOf("favourite f1 true", "favourite f1 false"), core.marked.toList())
    }

    @Test
    fun a_film_put_in_my_list_is_in_it_on_the_server() {
        val marks = Marks(core, scope, io)
        val model = FilmModel(core, "f1", scope, io, marks)
        model.load()
        val film = ready(model.state)
        assertFalse(film.favourite)
        assertTrue(marks.toggleListed(film.id, film.favourite))
        assertTrue(marks.shown("f1", Mark.MyList, film.favourite))
        assertTrue("not in My list on the server", "f1" in core.favourites)
        model.refresh()
        assertTrue("the page read again does not say it", ready(model.state).favourite)
        // Read after the change, the server has the last word: taken out elsewhere, it shows.
        core.favourites -= "f1"
        model.refresh()
        assertFalse(marks.shown("f1", Mark.MyList, ready(model.state).favourite))
    }

    @Test
    fun a_similar_titles_marks_follow_what_its_page_read_after_a_press() {
        // The server says what it holds when the page is read: a film and a series suggested.
        val suggesting = object : BobineCore by core {
            override fun film(id: String) = core.film(id).copy(similar = listOf(suggested("f2", Opens.Film)))

            override fun series(id: String) = core.series(id).copy(similar = listOf(suggested("s2", Opens.Series)))
        }
        val marks = Marks(core, scope, io)
        // Made favourites here, then taken out elsewhere before the pages are read.
        assertTrue(marks.toggleListed("f2", listed = false))
        assertTrue(marks.toggleListed("s2", listed = false))
        core.favourites -= setOf("f2", "s2")

        val film = FilmModel(suggesting, "f1", scope, io, marks).apply { load() }
        assertFalse("the film's similar title keeps the press made before its page was read", marks.favourite(ready(film.state).similar.single()))
        val series = SeriesModel(suggesting, "s1", scope, io, marks).apply { load() }
        assertFalse("the series' similar title keeps the press made before its page was read", marks.favourite(ready(series.state).similar.single()))
    }

    /** A title the server suggests, a favourite as the fake server holds it now. */
    private fun suggested(id: String, opens: Opens) = Card(id, opens, id, "Suggested $id", null, null, null, favourite = id in core.favourites)

    @Test
    fun a_page_read_before_a_press_does_not_undo_it() {
        val marks = Marks(core, scope, io)
        val asked = marks.stamp()
        marks.toggleWatched("f1", listed = false)
        // The page asked before the press comes back after it, saying what it said before.
        marks.heard(asked, listOf("f1"))
        assertTrue(marks.shown("f1", Mark.Watched, false))
    }

    @Test
    fun a_season_marked_as_watched_marks_each_of_its_episodes() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        val model = SeriesModel(core, "s1", scope, io, marks)
        model.load()
        assertEquals("opens on the season to watch next", FakeCore.SEASON_2, model.season)
        val episodes = ready(model.episodes)
        assertFalse(marks.allWatched(episodes))
        assertTrue(marks.toggleSeason(FakeCore.SEASON_2, episodes))
        assertTrue("not each episode shown watched at once", episodes.all { marks.shown(it.id, Mark.Watched, it.watched) })
        assertTrue(marks.allWatched(episodes))
        gate.countDown()
        waitUntil("the server answers") { episodes.none { marks.pending(it.id, Mark.Watched) } }
        assertEquals("one request, for the season", listOf("watched ${FakeCore.SEASON_2} true"), core.marked.toList())
        model.refresh()
        assertTrue("the server did not mark each episode", ready(model.episodes).all { it.watched })
        // Each one watched: the button marks the season unwatched.
        assertTrue(marks.toggleSeason(FakeCore.SEASON_2, ready(model.episodes)))
        waitUntil("the server answers") { episodes.none { marks.pending(it.id, Mark.Watched) } }
        assertEquals("watched ${FakeCore.SEASON_2} false", core.marked.last())
        assertFalse(marks.allWatched(ready(model.episodes)))
    }

    @Test
    fun a_title_marked_as_watched_leaves_continue_watching() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        val model = HomeModel(core, scope, io, marks)
        model.load()
        val home = ready(model.state)
        fun watching(home: org.bobine.core.Home) = homeRows(home, marks)[0].cards.map { it.title }
        assertEquals(listOf("The Quiet Harbour", "Tidewater"), watching(home))
        assertTrue(marks.toggleWatched(FakeCore.LOW_WATER.key, listed = false))
        assertEquals("not left at once, before the server answers", listOf("The Quiet Harbour"), watching(home))
        gate.countDown()
        waitUntil("the server answers") { !marks.pending(FakeCore.LOW_WATER.key, Mark.Watched) }
        // Back on the Home, asked again: the server's word, the same.
        model.refresh()
        assertEquals(listOf("The Quiet Harbour"), watching(ready(model.state)))
    }

    @Test
    fun a_title_marked_as_watched_leaves_see_all_of_continue_watching_at_once() {
        val marks = Marks(core, scope, io)
        val model = RowModel(core, Row.ContinueWatching, scope, io, marks)
        model.load()
        assertEquals(listOf("The Quiet Harbour", "Tidewater"), ready(model.shown).map { it.title })
        assertTrue(marks.toggleWatched(FakeCore.LOW_WATER.key, listed = false))
        assertEquals("kept until the page is asked again", listOf("The Quiet Harbour"), ready(model.shown).map { it.title })
    }

    @Test
    fun a_library_or_a_search_read_after_a_press_has_the_last_word() {
        val marks = Marks(core, scope, io)
        assertTrue(marks.toggleWatched("f1", listed = false))
        // Unmarked elsewhere since: the grid, read after the press, says what the server says.
        LibraryModel(core, FakeCore.FILMS, scope, io, marks = marks).need(0)
        assertFalse("the grid's page did not have the last word", marks.shown("f1", Mark.Watched, false))

        assertTrue(marks.toggleWatched("f1", listed = false))
        SearchModel(core, scope, io, pause = 0, marks = marks).type("harbour")
        assertFalse("the search did not have the last word", marks.shown("f1", Mark.Watched, false))
    }
}
