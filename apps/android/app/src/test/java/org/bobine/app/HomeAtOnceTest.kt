package org.bobine.app

import android.content.Context
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.bobine.core.Account
import org.bobine.core.Home
import org.bobine.core.KeptHome
import org.bobine.core.PlaylistCard
import org.bobine.core.SealedTokens
import org.bobine.core.Shelf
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
 * The Home there when the logo lands (#324): asked at once at a start, beside the question whether
 * the server answers, and the last one kept shown meanwhile, against a fake core and fake
 * downloads (invented titles).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeAtOnceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))
    private val downloads = FakeDownloads()
    private val account = Account("Lighthouse", USER)
    private val threads = CoroutineScope(Dispatchers.Default)

    /** The Home of the last start: fewer rows than the server's now. */
    private val kept = KeptHome(
        home = Home(
            continueWatching = listOf(FakeCore.HARBOUR_STARTED),
            nextUp = emptyList(),
            recentlyAdded = listOf(Shelf(FakeCore.FILMS, FakeCore.FILM_CARDS.take(2))),
            libraries = listOf(FakeCore.FILMS, FakeCore.SERIES),
            collections = true,
        ),
        featured = FakeCore.FEATURED.take(1),
        myList = FakeCore.FILM_CARDS.take(1),
        playlists = listOf(PlaylistCard("p9", "Rainy Sundays", 2, emptyList())),
    )

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    @After
    fun letGo() {
        core.homeGate?.countDown()
        downloads.answering?.countDown()
        threads.cancel()
    }

    private fun waitUntil(what: String, within: Long = 5_000, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + within
        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue("never: $what", condition())
    }

    @Test
    fun a_start_shows_the_last_home_then_the_fresh_one() {
        val fresh = core.home()
        core.asked.clear()
        core.kept = kept
        val gate = CountDownLatch(1).also { core.homeGate = it }
        val start = runBlocking { HomeStart.asked(core, threads, Dispatchers.IO) }
        val model = HomeModel(core, threads, Dispatchers.IO, start = start).apply { load() }

        waitUntil("the Home kept did not show while the fresh one was asked") { (model.state as? Load.Ready)?.value == kept.home }
        assertEquals("the featured titles kept", kept.featured, model.featuring.titles)
        assertEquals("the favourites kept", kept.myList, model.myList)
        assertEquals("the playlists kept", kept.playlists, model.playlists)

        gate.countDown()
        waitUntil("the fresh Home never took its place") { (model.state as? Load.Ready)?.value == fresh }
        assertEquals("the Home was asked twice: ${core.asked}", 1, core.asked.count { it == "home" })
        // A Home made again later in the session (its places rebuilt) shows no older Home over a fresher one.
        assertEquals("the Home kept is handed out again", null, start.takeKept())
    }

    @Test
    fun a_session_refused_leaves_nothing_kept_on_the_screen() {
        core.kept = kept
        val gate = CountDownLatch(1).also { core.homeGate = it }
        // The server no longer accepts the token.
        preferences.edit().clear().commit()
        val start = runBlocking { HomeStart.asked(core, threads, Dispatchers.IO) }
        val model = HomeModel(core, threads, Dispatchers.IO, start = start).apply { load() }
        waitUntil("the Home kept did not show while the server was asked") { (model.state as? Load.Ready)?.value == kept.home }

        gate.countDown()
        // The Home says it, and the app goes to the sign-in, as today.
        waitUntil("the Home kept stayed on the screen") { (model.state as? Load.Failed)?.signedOut == true }
    }

    @Test
    fun a_start_without_the_server_goes_to_the_downloads() {
        downloads.rows += row("f1", "The Quiet Harbour")
        downloads.answers = false
        val answer = CountDownLatch(1).also { downloads.answering = it }
        val start = HomeStart(kept, null)
        val shown = CopyOnWriteArrayList<Gate>()
        runBlocking {
            val landed = async(Dispatchers.Default) { landing(account, downloads, Dispatchers.IO, start) { shown += it } }
            waitUntil("the Home kept did not show while the server was asked") { shown.isNotEmpty() }
            assertEquals(listOf<Gate>(Gate.SignedIn(account, asking = true, start = start)), shown.toList())
            // Past the moment the downloads show when nothing is kept: still the Home kept.
            Thread.sleep(ASKING_SHOWS_AFTER_MS + 300)
            assertEquals(1, shown.size)
            assertFalse("landed before the server answered", landed.isCompleted)
            answer.countDown()
            assertEquals(Gate.SignedIn(account, offline = true, start = start), landed.await())
        }
        // Known gone, the server: the downloads open over the Home kept.
        assertTrue("the downloads do not open", downloadsOnLoss(wasOffline = false, offline = true))
        assertFalse("the downloads open again", downloadsOnLoss(wasOffline = true, offline = true))
        assertFalse("the downloads open with the server there", downloadsOnLoss(wasOffline = false, offline = false))
    }

    @Test
    fun the_home_is_asked_before_the_server_said_it_answers() {
        val answer = CountDownLatch(1).also { downloads.answering = it }
        runBlocking {
            val landed = async(Dispatchers.Default) {
                landing(account, downloads, Dispatchers.IO, HomeStart.asked(core, threads, Dispatchers.IO)) {}
            }
            waitUntil("the Home was not asked while the server was") { "home" in core.asked }
            assertFalse("the server had answered", "serverAnswers" in downloads.calls)
            answer.countDown()
            val gate = landed.await() as Gate.SignedIn
            assertEquals(Gate.SignedIn(account, start = gate.start), gate)

            // The Home takes what was asked: nothing is asked twice.
            val model = HomeModel(core, threads, Dispatchers.IO, start = gate.start).apply { load() }
            waitUntil("the Home never showed") { model.state is Load.Ready }
            assertEquals("the Home was asked twice: ${core.asked}", 1, core.asked.count { it == "home" })
        }
    }
}
