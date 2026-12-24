package org.bobine.app

import android.content.Context
import android.os.Looper
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Watched downloads that remove themselves (#299) against a fake core: the switch and its question,
 * the days chosen, WorkManager's daily run and the run of a start, and what the Downloads page says.
 * The rule itself is the core's, tested in Rust (`bobine_core::downloads::removal`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchedRemovalTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val downloads = FakeDownloads()
    private lateinit var work: WorkManager

    @Before
    fun start() {
        Phone.fake = downloads
        context.getSharedPreferences(Downloading.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val configuration = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
        work = WorkManager.getInstance(context)
    }

    @After
    fun end() {
        Phone.fake = null
    }

    /** A watched film that goes now, an episode that goes now, a film in 3 days. */
    private fun fill() {
        downloads.rows += row("f1", "The Quiet Harbour").copy(watched = true)
        downloads.rows += row("e1", "Low Water", series = "s1", season = 1, episode = 1).copy(watched = true)
        downloads.rows += row("f2", "Lone Wolves").copy(watched = true)
        downloads.going += mapOf("f1" to 0, "e1" to 0, "f2" to 3)
    }

    /** The unique work [name], once WorkManager holds it: a read right after a change may not see it yet. */
    private fun planned(name: String): WorkInfo {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val info = work.getWorkInfosForUniqueWork(name).get().firstOrNull { !it.state.isFinished }
            if (info != null) return info
            assertTrue("$name was not planned", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    private fun nothingPlanned(name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("$name is planned", work.getWorkInfosForUniqueWork(name).get().none { !it.state.isFinished })
    }

    private fun runOnce() = runBlocking { TestListenableWorkerBuilder<WatchedRemovalWorker>(context).build().doWork() }

    private fun settings() = SettingsModel(
        context,
        FakeCore(SealedTokens(context.getSharedPreferences("tokens-test", Context.MODE_PRIVATE), FakeSealer())),
        SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE)),
        downloads,
        CoroutineScope(Dispatchers.Unconfined),
        io = Dispatchers.Unconfined,
    )

    @Test
    fun off_nothing_is_ever_removed_by_itself() {
        fill()
        assertFalse("the switch is on at first", WatchedRemoval.on(context))
        WatchedRemoval.atStart(context)
        nothingPlanned(WatchedRemoval.AT_START)
        nothingPlanned(WatchedRemoval.WORK)

        runOnce()
        assertTrue("the core was asked to remove: ${downloads.calls}", downloads.calls.none { it.startsWith("removeWatched") })
        assertEquals(3, downloads.rows.size)
    }

    /** The ids of the rows, read under the lock WorkManager's runs change them under. */
    private fun ids() = synchronized(downloads.rows) { downloads.rows.map { it.id } }

    @Test
    fun on_it_works_with_the_app_closed_once_a_day_and_at_each_start() {
        fill()
        WatchedRemoval.turn(context, true)
        WatchedRemoval.atStart(context)
        val daily = planned(WatchedRemoval.WORK)
        assertEquals(TimeUnit.DAYS.toMillis(1), daily.periodicityInfo?.repeatIntervalMillis)

        // The run of the start, as WorkManager runs it: it waits for no network.
        val until = System.currentTimeMillis() + 10_000
        while ("removeWatched 7" !in downloads.calls) {
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("no run removed anything: ${downloads.calls}", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
        // The server heard first when it answers, then the core's rule, after the first 7 days.
        val calls = downloads.calls.toList()
        assertTrue("the run did not sync first: $calls", calls.indexOf("sync") in 0 until calls.indexOf("removeWatched 7"))
        assertEquals(listOf("f2"), ids())

        WatchedRemoval.turn(context, false)
        nothingPlanned(WatchedRemoval.WORK)
    }

    @Test
    fun the_days_chosen_are_kept_7_at_first() {
        assertEquals(7, WatchedRemoval.days(context))
        val page = settings()
        assertEquals(7, page.removeAfter)
        page.chooseRemoveAfter(14)
        assertEquals(14, WatchedRemoval.days(context))
        assertEquals(14, settings().removeAfter)
        assertEquals(listOf(3, 7, 14, 30), WatchedRemoval.DAYS)
    }

    @Test
    fun turning_the_switch_on_says_how_many_go_now_and_asks_before_they_do() {
        fill()
        val page = settings()
        // The server, asked first, says one more was not played for long enough.
        var waitedVisibly = false
        downloads.onSync = {
            waitedVisibly = page.checking
            downloads.going["f2"] = 0
        }
        page.changeRemoveByThemselves(true)
        assertTrue("the switch did not show it waits for the server", waitedVisibly)
        assertFalse(page.checking)
        assertEquals(3, page.turningOn)
        assertEquals("3 watched downloads are removed now.", turnOnQuestion(3))
        // Nothing is on, nothing gone, until the viewer says yes.
        assertFalse(page.removeByThemselves)
        assertFalse(WatchedRemoval.on(context))
        assertEquals(3, ids().size)

        page.cancelTurnOn()
        assertNull(page.turningOn)
        assertFalse(WatchedRemoval.on(context))

        // Asked again; then, before the yes, another one comes due: the yes removes exactly
        // what the question counted.
        downloads.onSync = {}
        page.changeRemoveByThemselves(true)
        assertEquals(3, page.turningOn)
        synchronized(downloads.rows) { downloads.rows += row("f4", "Salt Roads").copy(watched = true) }
        downloads.going["f4"] = 0
        page.confirmTurnOn()
        assertTrue(page.removeByThemselves)
        assertTrue(WatchedRemoval.on(context))
        assertEquals(listOf("f4"), ids())

        // From then on it is silent: the days changed ask nothing.
        page.chooseRemoveAfter(3)
        assertNull(page.turningOn)
    }

    @Test
    fun the_question_says_the_download_goes_from_this_phone() {
        assertEquals(
            "A watched download is removed from this phone once nothing has played it for 7 days, here or on another device. It can be downloaded again.",
            turnOnSays(7),
        )
    }

    @Test
    fun the_question_says_how_many_are_removed_now() {
        assertEquals("No watched download is removed now.", turnOnQuestion(0))
        assertEquals("1 watched download is removed now.", turnOnQuestion(1))
        assertEquals("3 watched downloads are removed now.", turnOnQuestion(3))
    }

    @Test
    fun the_downloads_page_says_when_a_watched_one_goes() {
        fill()
        assertEquals("Removed in 3 days", removedIn(3))
        assertEquals("Removed tomorrow", removedIn(1))
        assertEquals("Removed today", removedIn(0))

        val page = DownloadsModel(downloads, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined) {}
        // Nothing with the switch off.
        runBlocking { page.refresh() }
        assertTrue(page.leaving.isEmpty())

        page.removeAfter = 7
        runBlocking { page.refresh() }
        assertEquals(mapOf("f1" to 0, "e1" to 0, "f2" to 3), page.leaving)
        assertTrue("leaving 7" in downloads.calls)
    }
}
