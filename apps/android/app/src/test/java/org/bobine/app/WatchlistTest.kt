package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.bobine.core.Home
import org.bobine.core.KeptHome
import org.bobine.core.SealedTokens
import org.bobine.core.Shelf
import org.bobine.core.WatchDelay
import org.bobine.core.WatchlistPage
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

/**
 * The watchlist on the phone (#338), against a fake core and invented titles: its tile on the Home,
 * its page, the button of a title's page, its lines in the Settings, and nothing of it while none is
 * chosen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchlistTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test, but for a delay. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    /** Threads, for a server held on its way. */
    private val threads = CoroutineScope(Dispatchers.Default)

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    @After
    fun letGo() {
        core.watchlistGate?.countDown()
        core.inWatchlistGate?.countDown()
        core.homeGate?.countDown()
        threads.cancel()
    }

    private fun waitUntil(what: String, within: Long = 5_000, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + within
        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue("never: $what", condition())
    }

    private fun home(marks: Marks? = null, start: HomeStart? = null) =
        HomeModel(core, scope, io, marks, myListWait = 0, start = start).apply { load() }

    /**
     * The Home shown a second time: here the watchlist is read once the Home shows, so it takes its
     * place the next time, as when it comes after the rows.
     */
    private fun shownAgain() = home().apply { refresh() }

    private fun HomeModel.rows(): List<HomeRow> {
        val home = (state as? Load.Ready)?.value ?: error("not loaded: $state")
        return homeRows(home, slots = slots, myList = myList, featured = featuring.shown != null, playlists = playlists, watchlist = watchlist)
    }

    private fun page() = WatchlistModel(core, scope, io, undoFor = 0).apply { load() }

    private val ids: (WatchlistModel) -> Pair<List<String>, List<String>> = { model -> model.toWatch.map { it.id } to model.watched.map { it.id } }

    @Test
    fun with_no_watchlist_chosen_nothing_changes_anywhere() {
        val model = home()
        assertNull("a tile", model.watchlist)
        assertFalse("a row of the Home", model.rows().any { it.key == Slots.WATCHLIST })
        assertFalse("a line in Edit Home", model.slots.any { it.key == Slots.WATCHLIST })
        assertFalse("its placeholder", Slots.WATCHLIST in waitedRows(model.layout, model.hasWatchlist))
        val film = FilmModel(core, "f2", scope, io).apply { load() }
        assertNull("a film's page has the button", film.inWatchlist)
        val series = SeriesModel(core, "s1", scope, io).apply { load() }
        assertNull("a series' page has the button", series.inWatchlist)
        assertFalse("a change asked: ${core.marked}", core.marked.any { it.startsWith("watchlist") || it.startsWith("keep") })
    }

    @Test
    fun the_tile_comes_under_continue_watching_and_moves_and_hides_in_edit_home() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val model = shownAgain()
        assertEquals(FakeCore.WATCHLIST_PAGE, model.watchlist)
        val keys = model.rows().map { it.key }
        assertEquals("not under Continue watching: $keys", Slots.WATCHLIST, keys[keys.indexOf(Slots.CONTINUE_WATCHING) + 1])
        assertEquals("Edit Home does not name it", "Watchlist", model.slots.first { it.key == Slots.WATCHLIST }.label)

        // An order chosen before it: it still comes under Continue watching.
        val chosen = HomeLayout(listOf(Slots.NEXT_UP, Slots.CONTINUE_WATCHING, Slots.MY_LIST), emptySet())
        val slots = homeSlots(chosen, emptyList(), watchlist = true).map { it.key }
        assertEquals(listOf(Slots.NEXT_UP, Slots.CONTINUE_WATCHING, Slots.WATCHLIST, Slots.MY_LIST), slots.take(4))

        model.move(Slots.WATCHLIST, 0)
        assertEquals("it did not move", Slots.WATCHLIST, model.slots.first().key)
        model.show(Slots.WATCHLIST, false)
        assertFalse("hidden, it shows", model.rows().any { it.key == Slots.WATCHLIST })
        assertTrue("hidden, Edit Home lost it", model.slots.any { it.key == Slots.WATCHLIST && !it.shown })
    }

    @Test
    fun the_tile_says_how_many_are_to_watch_and_stays_with_nothing_to_watch() {
        assertEquals("24 to watch", toWatchLine(24))
        assertEquals("1 to watch", toWatchLine(1))
        assertEquals("Nothing to watch", toWatchLine(0))
        core.watchlistChosen = FakeCore.WATCHLIST
        core.watchlistPage = WatchlistPage(emptyList(), FakeCore.WATCHLIST_PAGE.watched)
        val row = shownAgain().rows().firstOrNull { it.key == Slots.WATCHLIST }
        assertTrue("the tile left with nothing to watch", row != null)
        assertEquals(emptyList<Any>(), row!!.watchlist!!.toWatch)
    }

    @Test
    fun the_tile_is_part_of_the_home_kept_for_the_next_start_and_the_home_does_not_wait_for_it() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val before = WatchlistPage(FakeCore.WATCHLIST_PAGE.toWatch.take(1), emptyList())
        core.kept = KeptHome(
            home = Home(listOf(FakeCore.HARBOUR_STARTED), emptyList(), listOf(Shelf(FakeCore.FILMS, FakeCore.FILM_CARDS.take(2))), listOf(FakeCore.FILMS), false),
            featured = emptyList(),
            myList = emptyList(),
            playlists = emptyList(),
            watchlist = before,
        )
        val gate = CountDownLatch(1).also { core.watchlistGate = it }
        val start = runBlocking { HomeStart.asked(core, threads, Dispatchers.IO) }
        val model = HomeModel(core, threads, Dispatchers.IO, start = start).apply { load() }
        waitUntil("the Home kept did not show its tile") { model.watchlist == before && model.state is Load.Ready }

        // The fresh Home came, its watchlist held on its way: the rows show, the tile kept keeps its place.
        waitUntil("the fresh Home waited for the watchlist") { "home" in core.asked && (model.state as? Load.Ready)?.value?.recentlyAdded?.firstOrNull()?.cards?.size == 3 }
        assertEquals("the tile of the last start left", before, model.watchlist)

        gate.countDown()
        waitUntil("the fresh watchlist never took the tile's place") { model.watchlist == FakeCore.WATCHLIST_PAGE }
        assertEquals("the watchlist was read more than once: ${core.asked}", 1, core.asked.count { it == "watchlist" })
    }

    @Test
    fun a_watchlist_read_after_the_home_showed_waits_for_the_next_time() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val gate = CountDownLatch(1).also { core.watchlistGate = it }
        val model = HomeModel(core, threads, Dispatchers.IO).apply { load() }
        waitUntil("the Home never showed") { model.state is Load.Ready }
        gate.countDown()
        waitUntil("the watchlist was never read") { "watchlist" in core.asked }
        Thread.sleep(200)
        assertNull("the tile pushed the rows down under the finger", model.watchlist)
        model.refresh()
        waitUntil("the tile did not show the next time") { model.watchlist == FakeCore.WATCHLIST_PAGE }
    }

    @Test
    fun the_page_lists_what_is_left_to_watch_then_the_watched_titles() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val model = page()
        assertEquals(listOf("f2", "f3", "s1") to listOf("f1"), ids(model))
        assertEquals("a series is one poster, its episodes left under it", "8 episodes left", model.toWatch[2].caption)
        assertEquals("Leaves in 5 days", model.watched[0].caption)
        // Play all: each title after the one before, a series by its next episode.
        val all = model.playAll()!!
        assertEquals("f2", all.item)
        assertEquals(listOf("f3", "e21"), all.playlist!!.map { it.id })
    }

    @Test
    fun keep_puts_a_watched_title_back_above_at_once() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val model = page()
        model.keep(model.watched.single())
        assertEquals(listOf("f2", "f3", "s1", "f1") to emptyList<String>(), ids(model))
        assertEquals("1998", model.toWatch.last().caption)
        assertTrue("the server was not told", "keep f1" in core.marked)
    }

    @Test
    fun a_keep_the_server_refuses_comes_back_and_says_why() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val model = page()
        core.watchlistFails = true
        model.keep(model.watched.single())
        assertEquals(listOf("f2", "f3", "s1") to listOf("f1"), ids(model))
        assertEquals("The server cannot be reached. Check the network.", model.said?.line)
    }

    @Test
    fun remove_from_watchlist_takes_a_title_out_at_once_with_undo() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val slow = WatchlistModel(core, scope, io, undoFor = 60_000).apply { load() }
        val copper = slow.toWatch[1]
        slow.remove(copper)
        assertEquals(listOf("f2", "s1"), slow.toWatch.map { it.id })
        assertEquals(copper, slow.taken)
        slow.undo()
        assertEquals("Undo did not bring it back", listOf("f2", "f3", "s1"), slow.toWatch.map { it.id })
        assertFalse("the server was asked before Undo passed", core.marked.any { it.startsWith("watchlist") })

        val model = WatchlistModel(core, threads, Dispatchers.IO, undoFor = 0).apply { load() }
        waitUntil("the page never came") { model.toWatch.isNotEmpty() }
        model.remove(model.toWatch[1])
        waitUntil("the server was not told") { "watchlist f3 false" in core.marked }
        assertEquals(listOf("f2", "s1"), model.toWatch.map { it.id })
    }

    @Test
    fun a_title_taken_out_then_put_back_from_its_page_shows_again() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val model = page()
        model.remove(model.toWatch[1])
        assertTrue("the server was not told", "watchlist f3 false" in core.marked)
        assertEquals(listOf("f2", "s1"), model.toWatch.map { it.id })
        // Put back from its own page: the next read of the page holds it again.
        model.refresh()
        assertEquals("the title put back stays hidden", listOf("f2", "f3", "s1"), model.toWatch.map { it.id })
    }

    @Test
    fun a_read_started_before_keep_was_answered_leaves_the_title_above() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val model = WatchlistModel(core, threads, Dispatchers.IO, undoFor = 0).apply { load() }
        waitUntil("the page never came") { model.watched.isNotEmpty() }
        // A read on its way, the server's page from before Keep.
        val gate = CountDownLatch(1).also { core.watchlistGate = it }
        model.refresh()
        waitUntil("the page was not read again") { core.asked.count { it == "watchlist" } == 2 }
        model.keep(model.watched.single())
        waitUntil("the server was not told") { "keep f1" in core.marked }
        Thread.sleep(100)
        gate.countDown()
        Thread.sleep(300)
        assertEquals("the title kept jumped back under Watched", listOf("f2", "f3", "s1", "f1"), model.toWatch.map { it.id })
        assertEquals(emptyList<String>(), model.watched.map { it.id })
    }

    @Test
    fun with_no_server_the_page_of_the_last_start_shows_and_its_changes_are_refused() {
        core.watchlistChosen = FakeCore.WATCHLIST
        core.kept = KeptHome(Home(emptyList(), emptyList(), emptyList(), emptyList(), false), emptyList(), emptyList(), emptyList(), FakeCore.WATCHLIST_PAGE)
        core.watchlistFails = true
        val model = page()
        assertEquals("the page of the last start is not shown", Load.Ready(FakeCore.WATCHLIST_PAGE), model.state)
        model.keep(model.watched.single())
        assertEquals("the change is shown", listOf("f1"), model.watched.map { it.id })
        assertEquals("The server cannot be reached. Check the network.", model.said?.line)

        // With no server, the Home keeps the tile of the last start.
        val home = home(start = HomeStart(core.kept, null))
        assertEquals(FakeCore.WATCHLIST_PAGE, home.watchlist)
    }

    @Test
    fun the_button_adds_or_takes_out_at_once_and_comes_back_when_the_server_refuses() {
        core.watchlistChosen = FakeCore.WATCHLIST
        val marks = Marks(core, scope, io)
        val film = FilmModel(core, "f5", scope, io, marks = marks).apply { load() }
        assertEquals("the button does not say the film is out", false, film.inWatchlist)
        assertTrue(marks.toggleWatchlist("f5", film.inWatchlist!!, watched = false))
        assertTrue("not shown in", marks.shown("f5", Mark.Watchlist, false))
        assertEquals("watchlist f5 true", core.marked.last())

        val series = SeriesModel(core, "s1", scope, io, marks = marks).apply { load() }
        assertEquals("a series in it does not say so", true, series.inWatchlist)
        core.marksFail = true
        marks.toggleWatchlist("s1", true, watched = false)
        assertTrue("a refusal did not put it back", marks.shown("s1", Mark.Watchlist, true))
        assertEquals(Marks.FAILED, marks.said?.line)
        assertEquals("Remove from Watchlist", watchlistAction(true))
        assertEquals("Add to Watchlist", watchlistAction(false))
        assertEquals(Icons.Bookmark, watchlistIcon(true))
        assertEquals(Icons.BookmarkOutline, watchlistIcon(false))
    }

    @Test
    fun a_titles_page_never_waits_for_the_watchlist_and_says_what_was_last_known() {
        core.watchlistChosen = FakeCore.WATCHLIST
        core.watchlistKnown = setOf("f2", "s1")
        // The server says whether the watchlist holds them only 5 s later.
        val gate = CountDownLatch(1).also { core.inWatchlistGate = it }
        val film = FilmModel(core, "f2", threads, Dispatchers.IO).apply { load() }
        val series = SeriesModel(core, "s1", threads, Dispatchers.IO).apply { load() }
        waitUntil("the film's page waited for the watchlist", within = 1_000) { film.state is Load.Ready }
        waitUntil("the series' page waited for the watchlist", within = 1_000) { series.state is Load.Ready }
        assertEquals("the film's button does not say what was last known", true, film.inWatchlist)
        assertEquals("the series' button does not say what was last known", true, series.inWatchlist)
        assertEquals("the long press does not say it as it opens", true, WatchlistAsk(core).known("f2"))
        assertEquals("a title it did not hold is said in it", false, WatchlistAsk(core).known("f9"))

        // The server's word takes its place when it comes.
        core.watchlistHeld -= "f2"
        Thread.sleep(4_000)
        gate.countDown()
        waitUntil("the server's word did not take the button's place") { film.inWatchlist == false }
        assertEquals(true, series.inWatchlist)

        // With none chosen, nothing known and none said: no button.
        core.watchlistKnown = null
        core.watchlistChosen = null
        val other = FilmModel(core, "f3", threads, Dispatchers.IO).apply { load() }
        waitUntil("the page never came") { other.state is Load.Ready && "in watchlist f3" in core.asked }
        Thread.sleep(100)
        assertNull("a button with no watchlist", other.inWatchlist)
    }

    @Test
    fun the_settings_choose_a_playlist_none_or_a_new_one_and_the_delay() {
        val home = home()
        val model = WatchlistSettingsModel(core, scope, home, io).apply { load() }
        assertNull("a playlist is said chosen", model.chosenName)

        model.choose(FakeCore.WATCHLIST)
        assertEquals("Watchlist", model.chosenName)
        assertEquals(FakeCore.WATCHLIST, core.watchlistChosen)
        assertEquals("the Home has no tile", FakeCore.WATCHLIST_PAGE, home.watchlist)

        model.chooseDelay(WatchDelay.ThirtyDays)
        assertEquals(WatchDelay.ThirtyDays, core.watchlistDelay)
        assertEquals("After 30 days", WatchDelay.ThirtyDays.label)

        model.choose(null)
        assertNull(core.watchlistChosen)
        assertNull("the tile stayed", home.watchlist)
        assertFalse("Edit Home still names it", home.slots.any { it.key == Slots.WATCHLIST })

        assertTrue(model.make("  To watch "))
        assertEquals("To watch", model.chosenName)
        assertTrue("make watchlist To watch" in core.asked)

        core.watchlistFails = true
        model.choose(null)
        assertEquals("a refused choice is shown", "To watch", model.chosenName)
        assertEquals("The server cannot be reached. Check the network.", model.error)
    }
}
