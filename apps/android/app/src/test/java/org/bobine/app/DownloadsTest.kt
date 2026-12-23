package org.bobine.app

import android.content.Context
import android.os.Environment
import android.os.Looper
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.UUID
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bobine.core.Account
import org.bobine.core.DownloadState
import org.bobine.core.RunEnd
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer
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
 * The downloads on the phone against a fake core: WorkManager's workers and their constraints (Wi-Fi
 * for a download, any network for the sync), the Download button, the Downloads page and where the
 * app opens with no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val downloads = FakeDownloads()
    private lateinit var work: WorkManager

    /** Inline: each call finishes before the next line of the test. */
    private val inline = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun start() {
        Phone.fake = downloads
        val configuration = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
        work = WorkManager.getInstance(context)
    }

    @After
    fun end() {
        Phone.fake = null
    }

    private fun only(name: String): WorkInfo = work.getWorkInfosForUniqueWork(name).get().single()

    /** The work once it ran: finished, or waiting for another try. */
    private fun ran(name: String): WorkInfo {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val info = only(name)
            if (info.state.isFinished || info.runAttemptCount > 0 && info.state == WorkInfo.State.ENQUEUED) return info
            assertTrue("$name did not run: ${info.state}", System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    /**
     * The work [name] once enqueued: `startOnce` enqueues from a listener, so a read right after the
     * start may find none yet, or the work it replaces ([replacing]).
     */
    private fun enqueued(name: String, replacing: UUID? = null): WorkInfo {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val info = work.getWorkInfosForUniqueWork(name).get().firstOrNull { !it.state.isFinished && it.id != replacing }
            if (info != null) return info
            assertTrue("$name was not enqueued", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    private fun constraintsMet(name: String) = WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(enqueued(name).id)

    @Test
    fun downloads_wait_for_wifi() {
        Downloading.start(context)
        val waiting = enqueued(Downloading.WORK)
        assertEquals(NetworkType.UNMETERED, waiting.constraints.requiredNetworkType)
        assertEquals(WorkInfo.State.ENQUEUED, waiting.state)
        assertFalse("the queue ran with no Wi-Fi", "run" in downloads.calls)

        constraintsMet(Downloading.WORK)
        assertEquals(WorkInfo.State.SUCCEEDED, ran(Downloading.WORK).state)
        assertTrue("the queue did not run on Wi-Fi", "run" in downloads.calls)
    }

    @Test
    fun a_download_cut_by_the_network_waits_for_it_again() {
        downloads.runEnd = RunEnd.WAITING
        Downloading.start(context)
        constraintsMet(Downloading.WORK)
        val again = ran(Downloading.WORK)
        // Tried again later, still on Wi-Fi only.
        assertEquals(WorkInfo.State.ENQUEUED, again.state)
        assertEquals(NetworkType.UNMETERED, again.constraints.requiredNetworkType)
    }

    @Test
    fun an_offline_play_is_sent_when_the_network_comes_back() {
        Syncing.start(context)
        val waiting = enqueued(Syncing.WORK)
        assertEquals(NetworkType.CONNECTED, waiting.constraints.requiredNetworkType)
        assertFalse("the plays were sent with no network", "sync" in downloads.calls)

        constraintsMet(Syncing.WORK)
        assertEquals(WorkInfo.State.SUCCEEDED, ran(Syncing.WORK).state)
        assertTrue("the plays were not sent", "sync" in downloads.calls)
    }

    @Test
    fun a_sync_that_finds_no_server_tries_again() {
        downloads.synced = false
        Syncing.start(context)
        constraintsMet(Syncing.WORK)
        assertEquals(WorkInfo.State.ENQUEUED, ran(Syncing.WORK).state)
    }

    @Test
    fun not_enough_space_refuses_the_download() {
        downloads.free = 1_100_000_000
        downloads.needed = 2_100_000_000
        var started = 0
        val button = DownloadButtonModel(downloads, Downloadable("f1"), inline, Dispatchers.Unconfined) { started++ }
        button.download()
        assertEquals("Not enough space: 2.1 GB needed, 1.1 GB free.", button.refusal)
        assertEquals("Download", button.label)
        assertEquals("the queue ran for a refused download", 0, started)
        assertNull(downloads.status("f1"))
    }

    @Test
    fun the_download_button_shows_the_progress_then_downloaded() {
        var started = 0
        val button = DownloadButtonModel(downloads, Downloadable("f1"), inline, Dispatchers.Unconfined) { started++ }
        assertEquals("Download", button.label)
        button.download()
        assertEquals(1, started)
        assertEquals("Queued", button.label)
        assertTrue(button.coming)

        downloads.set("f1", DownloadState.Downloading, received = 420_000_000)
        runBlocking { button.refresh() }
        assertEquals("42%", button.label)

        downloads.set("f1", DownloadState.Done, received = 1_000_000_000)
        runBlocking { button.refresh() }
        assertEquals("Downloaded", button.label)
        assertFalse(button.coming)
    }

    @Test
    fun with_no_network_the_app_opens_on_the_downloads() {
        downloads.answers = false
        assertEquals(StartsOn.DOWNLOADS, runBlocking { opening(downloads, Dispatchers.Unconfined) })
        // One question to the server, nothing else asked of it.
        assertEquals(listOf("serverAnswers"), downloads.calls)

        downloads.answers = true
        assertEquals(StartsOn.HOME, runBlocking { opening(downloads, Dispatchers.Unconfined) })
        assertEquals(StartsOn.HOME, runBlocking { opening(null, Dispatchers.Unconfined) })
    }

    @Test
    fun the_downloads_page_lists_films_then_series_by_season() {
        val listed = sections(
            listOf(
                row("e22", "Low Water", series = "s1", season = 2, episode = 2),
                row("f1", "The Quiet Harbour"),
                row("e11", "Ahoy", series = "s1", season = 1, episode = 1),
                row("e21", "High Tide", series = "s1", season = 2, episode = 1),
                row("f2", "Lone Wolves"),
            ),
        )
        assertEquals(listOf("Films", "Tide Tales · Season 1", "Tide Tales · Season 2"), listed.map { it.title })
        assertEquals(listOf("f1", "f2"), listed[0].rows.map { it.id })
        assertEquals(listOf("e21", "e22"), listed[2].rows.map { it.id })
    }

    @Test
    fun pausing_a_download_keeps_its_place_and_resuming_runs_the_queue() {
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Downloading, received = 300_000_000)
        downloads.rows += row("f2", "Lone Wolves", DownloadState.Queued, received = 0)
        var started = 0
        val page = DownloadsModel(downloads, inline, Dispatchers.Unconfined) { started++ }
        page.pause("f1")
        assertEquals(listOf("f1", "f2"), page.page!!.rows.map { it.id })
        assertEquals(DownloadState.Paused("Paused"), page.page!!.rows[0].state)
        assertEquals(300_000_000L, page.page!!.rows[0].received)
        assertEquals(0, started)

        page.resume("f1")
        assertEquals(DownloadState.Queued, page.page!!.rows[0].state)
        assertEquals(1, started)

        page.remove("f2")
        assertEquals(listOf("f1"), page.page!!.rows.map { it.id })
    }

    /** Waits for the fake's [call], while the worker runs on its own threads. */
    private fun waitFor(call: String, seconds: Long = 10) {
        val until = System.currentTimeMillis() + seconds * 1_000
        while (call !in downloads.calls && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun a_worker_the_system_stops_stops_its_transfer() {
        downloads.blocking = true
        val worker = TestListenableWorkerBuilder<DownloadWorker>(context).build()
        runBlocking {
            val working = launch(Dispatchers.Default) { worker.doWork() }
            withTimeout(10_000) { while ("run" !in downloads.calls) delay(10) }
            // What WorkManager does when the Wi-Fi goes or a time limit comes: it cancels the work.
            working.cancel()
            withTimeout(15_000) { working.join() }
        }
        assertTrue("the transfer went on after the work stopped", "stopped" in downloads.calls)
    }

    @Test
    fun signing_out_stops_the_download_running() {
        downloads.blocking = true
        Downloading.start(context)
        constraintsMet(Downloading.WORK)
        waitFor("run")
        assertTrue("the queue never ran", "run" in downloads.calls)
        Downloading.stop(context)
        waitFor("stopped", seconds = 8)
        assertTrue("the transfer went on after signing out", "stopped" in downloads.calls)
    }

    @Test
    fun a_new_download_does_not_wait_behind_a_retry() {
        downloads.runEnd = RunEnd.WAITING
        Downloading.start(context)
        constraintsMet(Downloading.WORK)
        val retry = ran(Downloading.WORK)
        assertEquals(1, retry.runAttemptCount)
        // A title queued while the last run waits for its retry, up to hours away: its run waits
        // for the Wi-Fi only.
        Downloading.start(context)
        assertEquals(0, enqueued(Downloading.WORK, replacing = retry.id).runAttemptCount)
        val waiting = work.getWorkInfosForUniqueWork(Downloading.WORK).get().filter { !it.state.isFinished }
        assertEquals(1, waiting.size)
    }

    @Test
    fun a_start_signed_in_runs_a_queue_left_waiting() {
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Done)
        runBlocking { Downloading.startIfQueued(context, downloads, Dispatchers.Unconfined) }
        assertTrue("a run with nothing to download", work.getWorkInfosForUniqueWork(Downloading.WORK).get().isEmpty())

        // Queued when its work ended (signed out, a session not found in time): it runs again.
        downloads.rows += row("f2", "Lone Wolves", DownloadState.Queued, received = 0)
        runBlocking { Downloading.startIfQueued(context, downloads, Dispatchers.Unconfined) }
        assertEquals(WorkInfo.State.ENQUEUED, enqueued(Downloading.WORK).state)
        assertEquals(1, work.getWorkInfosForUniqueWork(Downloading.WORK).get().size)
    }

    @Test
    fun a_paused_download_resumes_from_its_button() {
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Paused("Not enough space"), received = 300_000_000)
        var started = 0
        val button = DownloadButtonModel(downloads, Downloadable("f1"), inline, Dispatchers.Unconfined) { started++ }
        runBlocking { button.refresh() }
        assertEquals("Resume", button.label)
        assertEquals("Not enough space", button.why)
        button.tap()
        assertTrue("the press opens no sheet", button.choosing)
        button.goOn()
        assertEquals(DownloadState.Queued, downloads.status("f1")!!.state)
        assertEquals(1, started)
        assertEquals("Queued", button.label)
    }

    @Test
    fun removing_a_download_asks_first() {
        downloads.rows += row("f1", "The Quiet Harbour")
        val page = DownloadsModel(downloads, inline, Dispatchers.Unconfined) {}
        page.askRemove(downloads.rows[0])
        assertEquals("removed at one tap", listOf("f1"), downloads.rows.map { it.id })
        assertEquals("f1", page.removing?.id)
        page.keep()
        assertNull(page.removing)
        assertEquals(listOf("f1"), downloads.rows.map { it.id })

        page.askRemove(downloads.rows[0])
        page.confirmRemove()
        assertTrue(downloads.rows.isEmpty())
    }

    /** The server's player: what it was asked to play. */
    private class Server : ServerPlayer {
        val played = mutableListOf<String>()

        override fun play(item: String, version: String?, quality: Long?): ServerPlayback {
            played += "$item ${version ?: "-"}" + (quality?.let { " $it" } ?: "")
            return FakeServerPlayback()
        }

        override fun trailer(item: String): ServerPlayback {
            played += "trailer $item"
            return FakeServerPlayback()
        }
    }

    @Test
    fun a_downloaded_titles_trailer_plays_from_the_server() {
        downloads.rows += row("f1", "The Quiet Harbour")
        val server = Server()
        LocalFirst(server, downloads) { false }.trailer("f1")
        assertEquals(listOf("trailer f1"), server.played)
        assertTrue("the trailer played the download", downloads.calls.none { it.startsWith("play") })
    }

    @Test
    fun a_downloaded_title_plays_from_its_file() {
        downloads.rows += row("f1", "The Quiet Harbour")
        downloads.rows += row("f2", "Lone Wolves", DownloadState.Downloading, received = 0)
        val server = Server()
        val player = LocalFirst(server, downloads) { false }
        player.play("f1", null)
        player.play("f1", "s1")
        assertEquals(listOf("play f1 online", "play f1 online"), downloads.calls.filter { it.startsWith("play") })
        // Not downloaded whole, or another version than the one kept: the server's stream.
        player.play("f2", null)
        player.play("f1", "s2")
        player.play("f3", null)
        assertEquals(listOf("f2 -", "f1 s2", "f3 -"), server.played)
    }

    @Test
    fun a_downloaded_film_ignores_the_quality() {
        downloads.rows += row("f1", "The Quiet Harbour")
        val server = Server()
        val player = LocalFirst(server, downloads) { false }
        player.play("f1", null, 1_000_000L)
        assertEquals(listOf("play f1 online"), downloads.calls.filter { it.startsWith("play") })
        // Not downloaded: the server's stream, at the quality asked.
        player.play("f2", null, 8_000_000L)
        player.playNext("e3", "s2", 8_000_000L)
        assertEquals(listOf("f2 - 8000000", "e3 s2 8000000"), server.played)
    }

    @Test
    fun a_downloaded_next_episode_plays_from_its_file_whatever_its_version() {
        // Kept in the version s1; the one before it played in s2.
        downloads.rows += row("e2", "Bell Tower")
        val server = Server()
        val player = LocalFirst(server, downloads) { false }
        player.playNext("e2", "s2")
        assertEquals(listOf("play e2 online"), downloads.calls.filter { it.startsWith("play") })
        // Not downloaded: the server's stream, in the version asked.
        player.playNext("e3", "s2")
        assertEquals(listOf("e3 s2"), server.played)
    }

    @Test
    fun a_download_without_its_file_plays_from_the_server() {
        // Its file deleted outside the app: the download is finished, and its file does not play.
        downloads.rows += row("f1", "The Quiet Harbour", playable = false)
        val server = Server()
        LocalFirst(server, downloads) { false }.play("f1", null)
        assertEquals(listOf("f1 -"), server.played)
        assertTrue("the missing file was played", downloads.calls.none { it.startsWith("play") })
        // Its row says so, never Ready, online and offline: its Remove is there for it.
        assertEquals("File missing", said(downloads.rows[0]))
        assertEquals("File missing", said(downloads.rows[0], offline = true))
    }

    @Test
    fun a_download_waiting_for_the_network_says_so() {
        val queued = row("f1", "The Quiet Harbour", DownloadState.Queued, received = 250_000_000)
        val coming = row("f2", "Lone Wolves", DownloadState.Downloading, received = 250_000_000)
        assertEquals("Queued", said(queued))
        assertEquals("25% · 250 MB of 1.0 GB", said(coming))
        // No server: nothing moves until the network is back, and the row does not pretend it does.
        assertEquals("Waiting for the network · 25%", said(queued, offline = true))
        assertEquals("Waiting for the network · 25%", said(coming, offline = true))
        // Paused by the viewer stays paused.
        assertEquals("Paused · 25%", said(row("f3", "Ahoy", DownloadState.Paused("Paused"), received = 250_000_000), offline = true))
    }

    @Test
    fun an_offline_play_asks_nothing_of_the_server() {
        downloads.rows += row("f1", "The Quiet Harbour")
        val server = Server()
        LocalFirst(server, downloads) { true }.play("f1", null)
        assertEquals(listOf("play f1 offline"), downloads.calls.filter { it.startsWith("play") })
        assertTrue(server.played.isEmpty())
    }

    @Test
    fun a_download_opens_its_page_from_what_was_kept() {
        downloads.rows += row("f1", "The Quiet Harbour")
        val page = DownloadsModel(downloads, inline, Dispatchers.Unconfined) {}
        runBlocking { page.refresh() }
        page.open("f1")
        assertEquals("The Quiet Harbour", page.opened?.title)
        assertEquals("A lighthouse keeper finds a boat with no crew.", page.opened?.overview)
        assertEquals(listOf("page", "title f1"), downloads.calls)

        // Removed from its page, after a yes: the page closes.
        page.askRemoveOpened()
        assertEquals("f1", page.removing?.id)
        page.confirmRemove()
        assertNull(page.opened)
        assertTrue(downloads.rows.isEmpty())
    }

    @Test
    fun a_whole_file_plays_even_when_an_extra_failed() {
        // Its last thumbnail failed: the download says so, and its file is whole.
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Failed("the server answered with HTTP status 500"), playable = true)
        val server = Server()
        LocalFirst(server, downloads) { true }.play("f1", null)
        assertEquals(listOf("play f1 offline"), downloads.calls.filter { it.startsWith("play") })
        assertTrue(server.played.isEmpty())
    }

    @Test
    fun leaving_the_app_mid_film_leaves_a_sync_waiting() {
        val app = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        app.registry.addObserver(SyncOnLeaving(context))
        app.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertTrue("a sync before leaving", work.getWorkInfosForUniqueWork(Syncing.WORK).get().isEmpty())
        // The app goes to the background, a film playing: it may be killed there.
        app.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        val waiting = enqueued(Syncing.WORK)
        assertEquals(NetworkType.CONNECTED, waiting.constraints.requiredNetworkType)
    }

    @Test
    fun the_downloads_show_while_the_server_is_asked() {
        val account = Account("Lighthouse", "zoe")
        downloads.rows += row("f1", "The Quiet Harbour")
        val answer = CountDownLatch(1)
        downloads.answering = answer
        val shown = Collections.synchronizedList(mutableListOf<Gate>())
        runBlocking {
            val landed = async(Dispatchers.Default) { landing(account, downloads, Dispatchers.IO) { shown += it } }
            // A server that does not answer may take 15 s: the downloads show meanwhile.
            val until = System.currentTimeMillis() + 10_000
            while (shown.isEmpty() && System.currentTimeMillis() < until) delay(20)
            // Signed in, offline while it is asked: the bar is there, on the downloads.
            assertEquals(listOf<Gate>(Gate.SignedIn(account, offline = true, asking = true)), shown.toList())
            assertFalse("landed before the server answered", landed.isCompleted)
            answer.countDown()
            assertEquals(Gate.SignedIn(account), landed.await())
        }
    }

    @Test
    fun a_missing_storage_says_so_and_downloads_nothing() {
        val external = File(context.cacheDir, "external")
        assertEquals(File(external, "downloads"), downloadsFolder(external) { Environment.MEDIA_MOUNTED })
        // Not the app's internal folder: the downloads would look gone, and new ones go elsewhere.
        assertNull(downloadsFolder(external) { Environment.MEDIA_UNMOUNTED })
        assertNull(downloadsFolder(null) { Environment.MEDIA_MOUNTED })

        var started = 0
        val button = DownloadButtonModel(NoStorage, Downloadable("f1"), inline, Dispatchers.Unconfined) { started++ }
        button.download()
        assertEquals(NO_STORAGE, button.refusal)
        assertEquals("the queue ran with no storage", 0, started)
        val page = DownloadsModel(NoStorage, inline, Dispatchers.Unconfined) {}
        runBlocking { page.refresh() }
        assertEquals(NO_STORAGE, page.error)
    }

    @Test
    fun signing_out_says_the_downloads_stay() {
        downloads.rows += row("f1", "The Quiet Harbour")
        downloads.rows += row("e11", "Ahoy", series = "s1", season = 1, episode = 1, received = 500_000_000)
        val signedOut = mutableListOf<Boolean>()
        val leaving = SignOutModel(downloads, inline, Dispatchers.Unconfined) { remove -> signedOut += remove }
        leaving.ask()
        assertEquals("signed out before saying it", emptyList<Boolean>(), signedOut)
        assertEquals("2 downloads stay on this phone (1.5 GB): they are here again when you sign back in.", leaving.staying)

        leaving.cancel()
        assertNull(leaving.staying)
        assertEquals(emptyList<Boolean>(), signedOut)

        leaving.ask()
        leaving.keep()
        assertEquals(listOf(false), signedOut)
        assertEquals(2, downloads.rows.size)

        leaving.ask()
        leaving.removeThem()
        assertEquals(listOf(false, true), signedOut)
        runBlocking { removeAll(downloads, Dispatchers.Unconfined) }
        assertTrue(downloads.rows.isEmpty())

        // Nothing downloaded: nothing to say.
        leaving.ask()
        assertNull(leaving.staying)
        assertEquals(listOf(false, true, false), signedOut)
    }

    @Test
    fun an_update_available_can_be_started() {
        downloads.rows += row("f1", "The Quiet Harbour").copy(update = true)
        var started = 0
        val page = DownloadsModel(downloads, inline, Dispatchers.Unconfined) { started++ }
        page.update("f1")
        assertEquals(listOf("update f1"), downloads.calls.filter { it.startsWith("update") })
        assertEquals("the queue did not run for the update", 1, started)
        assertEquals(DownloadState.Queued, page.page!!.rows[0].state)
        assertTrue("the kept file stops playing during its update", page.page!!.rows[0].playable)
    }
}
