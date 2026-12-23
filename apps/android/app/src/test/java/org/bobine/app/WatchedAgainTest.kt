package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.bobine.core.EpisodeRow
import org.bobine.core.SealedTokens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A title watched once and started again (#286): the server lists it watched and in progress, and
 * only a press here takes it out of Continue watching. Against a fake core and invented titles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchedAgainTest {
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
        // The Quiet Harbour and The Long Table were watched once, and the Harbour started again.
        core.watchedBefore = setOf(FakeCore.QUIET_HARBOUR.key, FakeCore.GLASS_ORCHARD.key)
        core.filmWatched = true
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

    private fun home(marks: Marks) = HomeModel(core, scope, io, marks).also { it.load() }

    private fun row(home: HomeModel, marks: Marks, row: Row) = homeRows(ready(home.state), marks).firstOrNull { it.row == row }?.cards.orEmpty()

    @Test
    fun a_watched_film_started_again_is_in_continue_watching() {
        val marks = Marks(core, scope, io)
        val watching = row(home(marks), marks, Row.ContinueWatching)
        assertEquals("the Home left it out", listOf("The Quiet Harbour", "Tidewater"), watching.map { it.title })
        val harbour = watching.first()
        assertEquals("the server's watched mark", true, harbour.watched)
        assertEquals("its poster has no progress", 0.18f, marks.progress(harbour))

        val all = RowModel(core, Row.ContinueWatching, scope, io, marks).also { it.load() }
        assertEquals("See all left it out", listOf("The Quiet Harbour", "Tidewater"), ready(all.shown).map { it.title })
    }

    @Test
    fun its_page_offers_resume() {
        val marks = Marks(core, scope, io)
        val model = FilmModel(core, "f1", scope, io, marks).also { it.load() }
        val film = ready(model.state)
        assertTrue(film.watched)
        // Resume, and `18% watched`, follow the progress shown.
        assertEquals("the page offers Play", 0.18f, marks.progress(film))
        // A long press on its poster: Resume follows the same progress.
        val card = FakeCore.QUIET_HARBOUR.copy(progress = 0.18f, watched = true)
        assertNotNull("the poster's sheet says Play", marks.progress(card))
    }

    @Test
    fun its_poster_shows_both_and_so_do_an_episode_and_a_playlist_line() {
        val marks = Marks(core, scope, io)
        val card = FakeCore.QUIET_HARBOUR.copy(progress = 0.18f, watched = true)
        assertTrue(marks.watched(card))
        assertEquals("the poster shows no progress", 0.18f, marks.progress(card))

        val episode = EpisodeRow("e21", FakeCore.SEASON_2, 2, 1, "Low Water", null, null, 52, 0.23f, true)
        assertEquals("the episode shows no progress", 0.23f, marks.progress(episode))
        assertEquals("the series' button does not resume it", "Resume S2 · E1", seriesPlayLabel(episode))

        val line = FakeCore.line("f1", watched = true, progress = 0.4f)
        assertEquals("the playlist's line shows no progress", 0.4f, marks.progress(line))
        assertEquals("Watched", watchedLine(line))
    }

    @Test
    fun a_title_just_marked_as_watched_still_leaves_at_once_and_comes_back_if_the_server_refuses() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        core.marksFail = true
        val marks = Marks(core, scope, server)
        val home = home(marks)
        assertEquals(listOf("The Quiet Harbour", "Tidewater"), row(home, marks, Row.ContinueWatching).map { it.title })
        assertTrue(marks.toggleWatched(FakeCore.LOW_WATER.key, listed = false))
        assertEquals("not left at once", listOf("The Quiet Harbour"), row(home, marks, Row.ContinueWatching).map { it.title })
        gate.countDown()
        waitUntil("the server answers") { !marks.pending(FakeCore.LOW_WATER.key, Mark.Watched) }
        assertEquals("not back after the refusal", listOf("The Quiet Harbour", "Tidewater"), row(home, marks, Row.ContinueWatching).map { it.title })
        assertEquals(Marks.FAILED, marks.said?.line)
    }

    @Test
    fun a_title_just_marked_as_unwatched_shows_no_stale_progress() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        val model = FilmModel(core, "f1", scope, io, marks).also { it.load() }
        val film = ready(model.state)
        val card = FakeCore.QUIET_HARBOUR.copy(progress = 0.18f, watched = true)
        assertTrue(marks.toggleWatched(film.id, film.watched))
        assertNull("the page shows the old progress before the server answers", marks.progress(film))
        assertNull("the poster shows the old progress", marks.progress(card))
        gate.countDown()
        waitUntil("the server answers") { !marks.pending(film.id, Mark.Watched) }
        assertNull("the page shows the old progress", marks.progress(film))
        model.refresh()
        assertNull("the server started it over", marks.progress(ready(model.state)))

        // Refused: the progress comes back with the watched mark.
        core.marksFail = true
        val refused = Marks(core, scope, io)
        refused.toggleWatched(card.key, listed = true)
        assertEquals("the progress did not come back", 0.18f, refused.progress(card))
    }

    @Test
    fun an_episode_watched_before_and_next_again_stays_in_next_up() {
        val marks = Marks(core, scope, io)
        assertEquals("the Home left it out", listOf("Glass Orchard"), row(home(marks), marks, Row.NextUp).map { it.title })
        val all = RowModel(core, Row.NextUp, scope, io, marks).also { it.load() }
        assertEquals("See all left it out", "Glass Orchard", ready(all.shown).firstOrNull()?.title)
    }
}
