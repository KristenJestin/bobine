package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.bobine.core.Opens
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

/** The order of the Home's rows (#284), chosen by the viewer and kept per account, against the fake core. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeOrderTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val kept = context.getSharedPreferences(SharedHomeLayouts.NAME, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        kept.edit().clear().commit()
        core.account = ZOE
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    /** The Home as the app makes it: its order read from the app's preferences, as at a start. */
    private fun home(marks: Marks? = null) = HomeModel(core, scope, io, marks, layouts = SharedHomeLayouts(kept)).apply { load() }

    private fun HomeModel.rows(): List<HomeRow> {
        val home = (state as? Load.Ready)?.value
        assertTrue("not loaded: $state", home != null)
        return homeRows(home!!, slots = slots, myList = myList, featured = featuring.shown != null)
    }

    private fun HomeModel.headings() = rows().map { it.heading }

    @Test
    fun the_titles_in_progress_come_first() {
        val first = home().rows().first()
        assertEquals("the titles in progress are not first", Slots.CONTINUE_WATCHING, first.key)
        assertTrue("Continue watching shows posters, not wide cards", first.wide)
        assertEquals("films and episodes", listOf(Opens.Film, Opens.Series), first.cards.map { it.opens })
        assertEquals("their time left", listOf("1h 30m left", "S2 · E1 · 40m left"), first.cards.map { it.left })
        assertTrue("their progress", first.cards.all { it.progress != null })
    }

    @Test
    fun a_title_watched_before_and_started_again_shows_its_progress_and_time_left() {
        core.watchedBefore = setOf(FakeCore.QUIET_HARBOUR.key)
        val marks = Marks(core, scope, io)
        val film = home(marks).rows().first().cards.first()
        assertEquals("a film watched before and started again left Continue watching", "f1", film.key)
        assertEquals("its time left", "1h 30m left", film.left)
        assertTrue("its progress is hidden", marks.progress(film) != null)
        // Marked unwatched by a press here: it starts over, its progress and its time left gone.
        assertTrue(marks.toggleWatched(film.key, listed = true))
        assertNull("a press here left its progress", marks.progress(film))
    }

    @Test
    fun a_tap_on_a_title_in_progress_plays_it_from_where_it_stopped() {
        val model = home()
        val (film, episode) = model.rows().first().cards
        val played = mutableListOf<PlayRequest>()
        val opened = mutableListOf<Page>()
        model.resume(film, { played += it }, { opened += it })
        model.resume(episode, { played += it }, { opened += it })
        assertEquals(
            "the picture does not play from where the viewer stopped",
            listOf(PlayRequest("f1", resume = true), PlayRequest("e21", resume = true)),
            played,
        )
        assertTrue("the picture opened a page", opened.isEmpty())
        assertEquals("it asks where to start", 1_200.0, startWithoutAsking(1_200.0, resume = true))
        assertNull("a page's Play no longer asks where to start", startWithoutAsking(1_200.0, resume = false))
        assertEquals("a title never started asks", 0.0, startWithoutAsking(null, resume = false))
        assertEquals(
            "a tap on its name does not open its page",
            listOf(Page.Film("f1"), Page.Series("s1", toNext = true)),
            listOf(film.page(), episode.page()),
        )
    }

    @Test
    fun a_row_moved_stays_where_it_was_put() {
        val model = home()
        model.move(Slots.library(FakeCore.FILMS.id), 0)
        val moved = listOf("Recently added in Films", "Continue watching", "Next up")
        assertEquals("the Home does not show the row moved at once", moved, model.headings())
        // The app closed, then opened again.
        assertEquals("the order was not kept", moved, home().headings())
    }

    @Test
    fun a_hidden_row_leaves_the_home_and_comes_back() {
        val model = home()
        model.show(Slots.CONTINUE_WATCHING, false)
        assertEquals("the hidden row is still there", listOf("Next up", "Recently added in Films"), model.headings())
        assertEquals("Edit Home lost the hidden row's place", Slots.CONTINUE_WATCHING, model.slots[1].key)
        assertEquals("hidden is not kept", listOf("Next up", "Recently added in Films"), home().headings())
        model.show(Slots.CONTINUE_WATCHING, true)
        assertEquals(
            "the row does not come back at its place",
            listOf("Continue watching", "Next up", "Recently added in Films"),
            model.headings(),
        )
    }

    @Test
    fun a_row_can_be_moved_without_dragging() {
        val model = home()
        model.moveBy(Slots.NEXT_UP, -1)
        assertEquals("Move up did not move it", listOf("Next up", "Continue watching", "Recently added in Films"), model.headings())
        model.moveBy(Slots.NEXT_UP, 1)
        assertEquals("Move down did not move it", listOf("Continue watching", "Next up", "Recently added in Films"), model.headings())
        model.moveBy(Slots.FEATURED, -1)
        assertEquals("the first row went past the top", Slots.FEATURED, model.slots.first().key)
        val last = model.slots.last().key
        model.moveBy(last, 1)
        assertEquals("the last row went past the end", last, model.slots.last().key)
    }

    @Test
    fun the_featured_picture_is_a_row_like_the_others() {
        val model = home()
        assertEquals("the featured picture is not a row of Edit Home", "Featured picture", model.slots.first().label)
        assertFalse("the featured picture is not hidden at first", model.slots.first().shown)
        assertTrue("the featured picture shows at first", model.rows().none { it.featured })
        model.show(Slots.FEATURED, true)
        assertTrue("shown first, the featured picture is not the top", model.rows().first().featured)
        model.move(Slots.FEATURED, 2)
        assertEquals(
            "the featured picture is not shown lower",
            listOf(Slots.CONTINUE_WATCHING, Slots.NEXT_UP, Slots.FEATURED, Slots.library(FakeCore.FILMS.id)),
            model.rows().map { it.key },
        )
        // A server with no featured title: nothing shows in its place.
        core.featuredTitles = emptyList()
        assertTrue("an empty featured picture shows", home().rows().none { it.featured })
    }

    @Test
    fun a_new_library_shows_at_the_end_and_one_that_left_the_server_is_forgotten() {
        val gone = Slots.library("4444")
        val chosen = HomeLayout(
            listOf(gone, Slots.library(FakeCore.SERIES.id), Slots.NEXT_UP, Slots.FEATURED, Slots.CONTINUE_WATCHING, Slots.MY_LIST),
            hidden = setOf(gone, Slots.MY_LIST),
        )
        val now = homeSlots(chosen, listOf(FakeCore.FILMS, FakeCore.SERIES))
        assertEquals(
            "the order is broken",
            listOf(Slots.library(FakeCore.SERIES.id), Slots.NEXT_UP, Slots.FEATURED, Slots.CONTINUE_WATCHING, Slots.MY_LIST, Slots.library(FakeCore.FILMS.id)),
            now.map { it.key },
        )
        assertTrue("the new library is hidden", now.last().shown)
        assertEquals("Recently added in Films", now.last().label)
        assertEquals("the library gone is not forgotten", setOf(Slots.MY_LIST), now.layout().hidden)
        assertFalse("the library gone is not forgotten", gone in now.layout().order)
    }

    @Test
    fun every_row_hidden_still_leaves_edit_home_in_reach() {
        val model = home()
        model.slots.forEach { model.show(it.key, false) }
        assertTrue("a row hidden still shows", model.rows().isEmpty())
        assertEquals("Edit Home lost a row", 6, model.slots.size)
        assertTrue("a row is still shown", model.slots.none { it.shown })
        model.show(Slots.NEXT_UP, true)
        assertEquals("a row cannot be shown again", listOf("Next up"), model.headings())
    }

    @Test
    fun two_accounts_keep_their_own_order() {
        home().move(Slots.NEXT_UP, 0)
        core.account = NOOR
        val theirs = home()
        assertEquals(
            "another account took Zoe's order",
            listOf("Continue watching", "Next up", "Recently added in Films"),
            theirs.headings(),
        )
        theirs.show(Slots.CONTINUE_WATCHING, false)
        core.account = ZOE
        assertEquals(
            "Zoe's order is not hers",
            listOf("Next up", "Continue watching", "Recently added in Films"),
            home().headings(),
        )
    }

    @Test
    fun my_list_on_the_home_follows_the_changes_made_on_a_page() {
        val marks = Marks(core, scope, io)
        val model = home(marks)
        assertFalse("an empty My list shows", Slots.MY_LIST in model.rows().map { it.key })
        // Put in My list on Copper Sky's page, then back on the Home.
        assertTrue(marks.toggleListed("f3", listed = false))
        model.refresh()
        val row = model.rows().singleOrNull { it.key == Slots.MY_LIST }
        assertEquals("My list on the Home does not show the title added", listOf("Copper Sky"), row?.cards?.map { it.title })
        assertEquals("See all of My list does not open it", Page.Lists, row?.seeAll)
        // Taken out on its page: it leaves the Home at once.
        assertTrue(marks.toggleListed("f3", listed = true))
        assertFalse("a title taken out stays", Slots.MY_LIST in model.rows().map { it.key })
    }

    private fun waitUntil(what: String, within: Long = 5_000, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + within
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(10)
        }
    }

    @Test
    fun many_quick_changes_keep_the_last() {
        val shared = SharedHomeLayouts(kept)
        // The first write is the slowest: written apart, it would land last.
        val slowFirst = object : HomeLayouts {
            var writes = 0

            override fun read(account: String) = shared.read(account)

            override fun keep(account: String, layout: HomeLayout) {
                if (writes++ == 0) Thread.sleep(300)
                shared.keep(account, layout)
            }
        }
        val threads = CoroutineScope(Dispatchers.Default)
        try {
            val model = HomeModel(core, threads, Dispatchers.IO, layouts = slowFirst).apply { load() }
            waitUntil("the Home shows") { model.state is Load.Ready }
            model.moveBy(Slots.NEXT_UP, -1)
            model.show(Slots.MY_LIST, false)
            model.moveBy(Slots.CONTINUE_WATCHING, 2)
            model.show(Slots.FEATURED, true)
            Thread.sleep(600)
            assertEquals("an earlier change was kept over the last", model.slots.layout(), shared.read(ZOE))
        } finally {
            threads.cancel()
        }
    }

    companion object {
        const val ZOE = "a1b2c3d4/zoe-id"
        const val NOOR = "a1b2c3d4/noor-id"
    }
}
