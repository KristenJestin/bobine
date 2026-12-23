package org.bobine.app

import android.content.Context
import android.os.Looper
import java.util.UUID
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bobine.core.DownloadState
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Settings page's choices (#241) against a fake core: the network the downloads wait for, the
 * watched downloads removed, and what is kept from one start to the next.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val downloads = FakeDownloads()
    private lateinit var work: WorkManager

    @Before
    fun start() {
        Phone.fake = downloads
        context.getSharedPreferences(Downloading.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE).edit().clear().commit()
        val configuration = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
        work = WorkManager.getInstance(context)
    }

    @After
    fun end() {
        Phone.fake = null
    }

    private fun wifiOnly(on: Boolean) = runBlocking { Downloading.setWifiOnly(context, on, downloads, Dispatchers.Unconfined) }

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

    /** The work [id] once it ran: finished, or waiting for another try. */
    private fun ran(id: UUID): WorkInfo {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val info = work.getWorkInfoById(id).get()!!
            if (info.state.isFinished || info.runAttemptCount > 0 && info.state == WorkInfo.State.ENQUEUED) return info
            assertTrue("the work did not run: ${info.state}", System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    private fun waitFor(call: String, seconds: Long = 10) {
        val until = System.currentTimeMillis() + seconds * 1_000
        while (call !in downloads.calls && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun downloads_wait_for_wifi_when_the_setting_is_on_and_use_any_network_when_it_is_off() {
        assertTrue("Only on Wi-Fi is not on at first", Downloading.wifiOnly(context))
        Downloading.start(context)
        val onWifi = enqueued(Downloading.WORK)
        assertEquals(NetworkType.UNMETERED, onWifi.constraints.requiredNetworkType)

        wifiOnly(false)
        assertFalse(Downloading.wifiOnly(context))
        Downloading.start(context)
        assertEquals(NetworkType.CONNECTED, enqueued(Downloading.WORK, replacing = onWifi.id).constraints.requiredNetworkType)
    }

    @Test
    fun turning_it_off_starts_the_queue_that_waited() {
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Queued, received = 0)
        Downloading.start(context)
        val waiting = enqueued(Downloading.WORK)
        assertEquals(NetworkType.UNMETERED, waiting.constraints.requiredNetworkType)

        wifiOnly(false)
        val now = enqueued(Downloading.WORK, replacing = waiting.id)
        assertEquals("the queue still waits for Wi-Fi", NetworkType.CONNECTED, now.constraints.requiredNetworkType)
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(now.id)
        ran(now.id)
        assertTrue("the queue did not run on mobile data", "run" in downloads.calls)
    }

    @Test
    fun turning_it_on_stops_the_download_running_over_mobile_data() {
        wifiOnly(false)
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Queued, received = 0)
        downloads.blocking = true
        Downloading.start(context)
        val running = enqueued(Downloading.WORK)
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(running.id)
        waitFor("run")
        assertTrue("the queue never ran", "run" in downloads.calls)

        wifiOnly(true)
        waitFor("stopped", seconds = 8)
        assertTrue("the transfer went on over mobile data", "stopped" in downloads.calls)
        // Still queued, its part kept by the core: it waits for Wi-Fi now.
        assertEquals(NetworkType.UNMETERED, enqueued(Downloading.WORK, replacing = running.id).constraints.requiredNetworkType)
    }

    @Test
    fun removing_watched_downloads_removes_the_watched_ones_only() {
        downloads.rows += row("f1", "The Quiet Harbour", size = 2_000_000_000).copy(watched = true)
        downloads.rows += row("f2", "Lone Wolves")
        downloads.rows += row("e1", "Low Water", series = "s1", season = 1, episode = 1, size = 1_100_000_000).copy(watched = true)
        // Watched on the server, queued again by the viewer: not a download to throw away.
        downloads.rows += row("f3", "Salt Roads", DownloadState.Queued, received = 0).copy(watched = true)

        val watched = watchedDownloads(downloads.page().rows)
        assertEquals(listOf("f1", "e1"), watched.map { it.id })
        assertEquals("Remove 2 watched downloads? They take 3.1 GB.", removeQuestion(watched))

        val removed = runBlocking { removeWatched(downloads, Dispatchers.Unconfined) }
        assertEquals(2, removed)
        assertEquals(listOf("f2", "f3"), downloads.rows.map { it.id })
    }

    /** The page's model over the kept preferences, a fake core, and the player's qualities. */
    private fun page(prefs: PlayerPrefs) = SettingsModel(
        context,
        FakeCore(SealedTokens(context.getSharedPreferences("tokens-test", Context.MODE_PRIVATE), FakeSealer())),
        prefs,
        downloads,
        CoroutineScope(Dispatchers.Unconfined),
        qualities = QUALITIES,
        io = Dispatchers.Unconfined,
    )

    private fun kept() = SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE))

    @Test
    fun the_quality_on_wifi_is_original_until_the_viewer_chooses_one() {
        val settings = page(kept())
        assertEquals("not Original at first", null, settings.wifiQuality)
        settings.chooseWifiQuality(20_000_000)
        assertEquals(20_000_000L, kept().wifiQuality)
        assertEquals(20_000_000L, settings.wifiQuality)
        // What the player starts a film at on Wi-Fi.
        assertEquals(20_000_000L, startingQuality(kept(), metered = false))
    }

    @Test
    fun the_quality_on_mobile_data_is_8_mbps_until_the_viewer_chooses_one() {
        val settings = page(kept())
        assertEquals("not 8 Mb/s at first", MOBILE_DATA_QUALITY, settings.mobileQuality)
        settings.chooseMobileQuality(null)
        assertEquals("Original was not kept", null, kept().mobileQuality)
        assertEquals(null, startingQuality(kept(), metered = true))
    }

    @Test
    fun the_settings_survive_a_restart() {
        kept().let {
            assertFalse("intros are skipped by themselves at first", it.skipIntros)
            assertTrue("the next episode waits for a tap at first", it.playNext)
        }
        kept().apply {
            fitMode = FitMode.Stretch
            subtitleScale = 1.4
            skipIntros = true
            playNext = false
        }
        wifiOnly(false)

        // A new start reads them afresh.
        val again = kept()
        assertEquals(FitMode.Stretch, again.fitMode)
        assertEquals(1.4, again.subtitleScale, 0.001)
        assertTrue(again.skipIntros)
        assertFalse(again.playNext)
        assertFalse(Downloading.wifiOnly(context))
    }

    private companion object {
        /** The player's qualities under Original, as the core gives them. */
        val QUALITIES = listOf(40_000_000L, 20_000_000L, 10_000_000L, 8_000_000L, 6_000_000L, 4_000_000L, 2_000_000L, 1_000_000L)
    }
}
