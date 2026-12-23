package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import org.bobine.core.SealedTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The top of the Home (#238): a featured title of the server at a time, against the fake core. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeTopTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    /** The featured picture shown first: hidden, it is not asked (#284). */
    private fun featuredFirst() = MemoryHomeLayouts().apply { keep("", HomeLayout(listOf(Slots.FEATURED), emptySet())) }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(10)
        }
    }

    @Test
    fun the_home_shows_a_featured_title_and_play_starts_it() {
        val model = HomeModel(core, scope, io, layouts = featuredFirst()).apply { load() }
        assertEquals(listOf("The Quiet Harbour", "Tidewater", "Copper Sky"), model.featuring.titles.map { it.title })
        assertEquals("The Quiet Harbour", model.featuring.shown?.title)

        val played = mutableListOf<PlayRequest>()
        val opened = mutableListOf<Page>()
        model.play(model.featuring.titles[0], { played += it }, { opened += it })
        assertEquals("a film plays, asking where to start", listOf(PlayRequest("f1")), played)
        model.play(model.featuring.titles[1], { played += it }, { opened += it })
        assertEquals("a series plays the episode its page would play", PlayRequest("e21"), played.last())
        assertTrue("Play opened a page", opened.isEmpty())

        // No featured title: the rows start at the top, as before.
        core.featuredTitles = emptyList()
        val bare = HomeModel(core, scope, io, layouts = featuredFirst()).apply { load() }
        assertTrue(bare.featuring.titles.isEmpty())
        assertTrue("the Home failed with no featured title", bare.state is Load.Ready)
    }

    @Test
    fun the_home_shows_once_its_featured_title_has_answered_and_never_jumps() {
        val threads = CoroutineScope(Dispatchers.Default)
        try {
            // The titles answer a moment after the rows: the Home shows with them, at once whole.
            val gate = CountDownLatch(1).also { core.featuredGate = it }
            val model = HomeModel(core, threads, Dispatchers.IO, featuredWait = 3_000, layouts = featuredFirst()).apply { load() }
            waitUntil("the rows are asked") { "home" in core.asked }
            Thread.sleep(300)
            assertTrue("the rows showed before the picture", model.state is Load.Loading)
            gate.countDown()
            waitUntil("the Home shows") { model.state is Load.Ready }
            assertEquals("the Home showed without its picture", "The Quiet Harbour", model.featuring.shown?.title)

            // Too late: the rows show without them, and they wait for the next time the Home shows.
            val late = CountDownLatch(1).also { core.featuredGate = it }
            val slow = HomeModel(core, threads, Dispatchers.IO, featuredWait = 200, layouts = featuredFirst()).apply { load() }
            waitUntil("the Home shows without waiting for its picture") { slow.state is Load.Ready }
            late.countDown()
            Thread.sleep(300)
            assertEquals("a late picture pushed the rows down", null, slow.featuring.shown)
            core.featuredGate = null
            slow.refresh()
            waitUntil("the late picture shows the next time the Home shows") { slow.featuring.shown != null }
        } finally {
            core.featuredGate = null
            threads.cancel()
        }
    }

    @Test
    fun the_featured_titles_change_by_themselves_and_with_a_swipe_and_stop_when_not_seen() {
        val featuring = Featuring(every = 40)
        featuring.show(FakeCore.FEATURED)
        featuring.next()
        assertEquals("a swipe does not show the next title", 1, featuring.at)
        featuring.previous()
        featuring.previous()
        assertEquals("a swipe back from the first does not show the last", 2, featuring.at)
        featuring.next()
        assertEquals(0, featuring.at)

        val turning = CoroutineScope(Dispatchers.Default)
        try {
            turning.launch { featuring.turn() }
            Thread.sleep(300)
            assertEquals("the titles turned while not seen", 0, featuring.at)
            featuring.seen = true
            waitUntil("the next title comes by itself") { featuring.at == 1 }
            waitUntil("the titles go round") { featuring.at == 0 }
            featuring.seen = false
            // A turn already under way ends; then nothing moves.
            Thread.sleep(200)
            val stopped = featuring.at
            Thread.sleep(400)
            assertEquals("the titles turned while not seen", stopped, featuring.at)
        } finally {
            turning.cancel()
        }

        // The server's titles again: the one showing stays.
        featuring.show(FakeCore.FEATURED)
        featuring.next()
        val showing = featuring.shown
        featuring.show(FakeCore.FEATURED.reversed())
        assertEquals("a refresh changed the title showing", showing, featuring.shown)
    }
}
