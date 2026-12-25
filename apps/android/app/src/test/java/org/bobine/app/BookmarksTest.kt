package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.bobine.app.FakeCore.Companion.FILM_CARDS
import org.bobine.app.FakeCore.Companion.LOW_WATER
import org.bobine.app.FakeCore.Companion.QUIET_HARBOUR
import org.bobine.app.FakeCore.Companion.SERIES_CARDS
import org.bobine.app.FakeCore.Companion.WATCHLIST
import org.bobine.app.FakeCore.Companion.WATCHLIST_PAGE
import org.bobine.core.Home
import org.bobine.core.KeptHome
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The watchlist's bookmark on the posters (#358), against a fake core and invented titles: which
 * titles wear it, known once with the watchlist's read and never asked per poster, how it follows
 * a press, and where it never shows. How it looks is the emulator's (`PosterMarksOnTheEmulatorTest`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookmarksTest {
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
    fun stop() {
        core.markGate?.countDown()
        server.close()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(10)
        }
    }

    private fun home(marks: Marks, start: HomeStart? = null) = HomeModel(core, scope, io, marks, myListWait = 0, start = start).apply { load() }

    /** Amber Fields and Copper Sky are to watch, The Quiet Harbour watched, Tidewater by its next episode. */
    private val amber = FILM_CARDS[1]
    private val outside = FILM_CARDS[3]
    private val tidewater = SERIES_CARDS[0]

    @Test
    fun with_no_watchlist_chosen_in_settings_no_mark_anywhere() {
        val marks = Marks(core, scope, io)
        val home = home(marks)
        assertFalse("a poster wears a bookmark with no watchlist chosen", marks.inWatchlist(amber))
        assertFalse("a series wears one", marks.inWatchlist(tidewater))
        assertFalse("a playlist's line wears one", marks.inWatchlist(FakeCore.line(amber.id)))

        // Chosen, then none again: the bookmarks leave with it.
        val settings = WatchlistSettingsModel(core, scope, home, io).apply { load() }
        settings.choose(WATCHLIST)
        assertTrue("a title of the watchlist chosen in Settings wears no bookmark", marks.inWatchlist(amber))
        settings.choose(null)
        assertFalse("the bookmark stayed once no watchlist is chosen", marks.inWatchlist(amber))
    }

    @Test
    fun the_titles_of_the_watchlist_are_known_once_with_its_read_and_never_asked_per_poster() {
        core.watchlistChosen = WATCHLIST
        val marks = Marks(core, scope, io)
        home(marks)
        assertTrue("a film to watch wears no bookmark", marks.inWatchlist(amber))
        assertTrue("a film watched, still in the watchlist, wears no bookmark", marks.inWatchlist(QUIET_HARBOUR))
        assertFalse("a film outside the watchlist wears one", marks.inWatchlist(outside))
        assertTrue("a film's line of a playlist wears no bookmark", marks.inWatchlist(FakeCore.line(amber.id)))
        assertEquals("the watchlist was read more than once: ${core.asked}", 1, core.asked.count { it == "watchlist" })
        assertFalse("a poster asked the server: ${core.asked}", core.asked.any { it.startsWith("in watchlist") })

        // Its page read again says what it holds now.
        core.watchlistPage = WATCHLIST_PAGE.copy(toWatch = listOf(outside))
        WatchlistModel(core, scope, io, undoFor = 0, marks = marks).load()
        assertTrue("the page's read did not reach the posters", marks.inWatchlist(outside))
        assertFalse("a title gone from the watchlist kept its bookmark", marks.inWatchlist(amber))
    }

    @Test
    fun a_series_shows_it_when_it_is_in_the_watchlist_its_episodes_do_not() {
        core.watchlistChosen = WATCHLIST
        val marks = Marks(core, scope, io)
        home(marks)
        assertTrue("a series of the watchlist wears no bookmark", marks.inWatchlist(tidewater))
        assertFalse("an episode's card of the series wears one", marks.inWatchlist(LOW_WATER))
        val episodeLine = FakeCore.line("e21").copy(opens = Opens.Series, page = tidewater.id)
        assertFalse("an episode's line of a playlist wears one", marks.inWatchlist(episodeLine))
    }

    @Test
    fun it_follows_a_press_at_once_and_comes_back_if_the_server_refuses() {
        core.watchlistChosen = WATCHLIST
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        marks.heardWatchlist(marks.stamp(), WATCHLIST_PAGE)
        assertTrue(marks.toggleWatchlist(outside.id, listed = false, watched = false))
        assertTrue("the bookmark waits for the server", marks.inWatchlist(outside))
        gate.countDown()
        waitUntil("the server answers") { !marks.pending(outside.id, Mark.Watchlist) }
        assertTrue(marks.inWatchlist(outside))

        // Refused: it comes back as it was, and says so.
        core.markGate = null
        core.marksFail = true
        val refused = Marks(core, scope, io)
        refused.heardWatchlist(refused.stamp(), WATCHLIST_PAGE)
        refused.toggleWatchlist(amber.id, listed = true, watched = false)
        assertTrue("the bookmark stays gone though the server refused", refused.inWatchlist(amber))
        assertEquals(Marks.FAILED, refused.said?.line)
    }

    @Test
    fun a_press_the_server_took_stays_when_a_list_says_nothing_of_it() {
        core.watchlistChosen = WATCHLIST
        val marks = Marks(core, scope, io)
        val asked = marks.stamp()
        marks.toggleWatchlist(outside.id, listed = false, watched = false)
        // The watchlist asked before the press answered, then a row asked after it.
        marks.heardWatchlist(asked, WATCHLIST_PAGE)
        assertTrue("a read asked before the press took its bookmark", marks.inWatchlist(outside))
        marks.heard(marks.stamp(), listOf(outside.id))
        assertTrue("a row asked after the press took its bookmark", marks.inWatchlist(outside))
        marks.toggleWatchlist(amber.id, listed = true, watched = false)
        marks.heard(marks.stamp(), listOf(amber.id))
        assertFalse("a title taken out wears its bookmark again", marks.inWatchlist(amber))
    }

    @Test
    fun a_title_taken_out_on_the_watchlists_page_loses_it_everywhere() {
        core.watchlistChosen = WATCHLIST
        val marks = Marks(core, scope, io)
        val page = WatchlistModel(core, scope, io, undoFor = 0, marks = marks).apply { load() }
        assertTrue("a film to watch wears no bookmark", marks.inWatchlist(amber))
        page.remove(amber)
        assertFalse("a title taken out on the page kept its bookmark elsewhere", marks.inWatchlist(amber))
        // Refused, it stays in the watchlist, and its bookmark with it.
        core.marksFail = true
        page.remove(tidewater)
        assertTrue("a refusal took the bookmark", marks.inWatchlist(tidewater))
    }

    @Test
    fun not_on_the_watchlists_own_page_nor_its_tile() {
        assertFalse("the watchlist's page shows bookmarks", WATCHLIST_BOOKMARKS)
        core.watchlistChosen = WATCHLIST
        val model = home(Marks(core, scope, io)).apply { refresh() }
        val home = (model.state as Load.Ready<Home>).value
        val tile = homeRows(home, slots = model.slots, watchlist = model.watchlist).single { it.key == Slots.WATCHLIST }
        assertEquals("the tile has posters of its own", emptyList<Any>(), tile.cards)
    }

    @Test
    fun a_screen_reader_hears_in_your_watchlist_with_the_title() {
        assertEquals("In your watchlist", IN_WATCHLIST_SAID)
    }

    @Test
    fun with_downloaded_titles_offline_the_marks_follow_what_is_already_known() {
        core.watchlistChosen = WATCHLIST
        core.watchlistFails = true
        val kept = KeptHome(Home(emptyList(), emptyList(), emptyList(), emptyList(), false), emptyList(), emptyList(), emptyList(), WATCHLIST_PAGE)
        val marks = Marks(core, scope, io)
        home(marks, HomeStart(kept, null))
        assertTrue("the watchlist of the last start puts no bookmark", marks.inWatchlist(amber))
        assertFalse(marks.inWatchlist(outside))
        WatchlistModel(core, scope, io, undoFor = 0, marks = marks).load()
        assertTrue("a read that failed took the bookmarks", marks.inWatchlist(amber))

        // Nothing known, nothing shown.
        val none = Marks(core, scope, io)
        home(none)
        assertFalse("a bookmark with nothing known", none.inWatchlist(amber))
    }
}
