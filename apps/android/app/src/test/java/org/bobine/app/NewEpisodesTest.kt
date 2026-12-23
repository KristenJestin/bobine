package org.bobine.app

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.EpisodesCheck
import org.bobine.core.NewEpisodes
import org.bobine.core.Picture
import org.bobine.core.PictureKind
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
 * The phone told of new episodes (#243) against a fake core: the periodic work and its
 * constraints, run by WorkManager's test driver, the notifications it posts, and what a tap opens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewEpisodesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = EpisodesCore(FakeCore(SealedTokens(preferences, FakeSealer())))
    private lateinit var work: WorkManager

    @Before
    fun start() {
        preferences.edit().clear().commit()
        context.getSharedPreferences("notifications", Context.MODE_PRIVATE).edit().clear().commit()
        Phone.fakeCore = core
        val configuration = Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, configuration)
        work = WorkManager.getInstance(context)
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun end() {
        Phone.fakeCore = null
    }

    private val notifications get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    /** The series' notifications, the group's summary left out. */
    private val told get() = notifications.filter { it.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 }

    /** The work of the checks once WorkManager holds it in [state]: a read right after a change may not see it yet. */
    private fun checks(state: WorkInfo.State): WorkInfo {
        val until = System.currentTimeMillis() + 10_000
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val info = work.getWorkInfosForUniqueWork(EpisodeChecks.WORK).get().firstOrNull()
            if (info?.state == state) return info
            assertTrue("the checks are not ${state.name}: ${info?.state}", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    /** One check, as WorkManager runs it. */
    private fun checkOnce() = runBlocking { TestListenableWorkerBuilder<NewEpisodesWorker>(context).build().doWork() }

    private fun tidewater(body: String = "S2 · E2 is available") = NewEpisodes(
        seriesTitle = "Tidewater",
        body = body,
        poster = Picture("series-1", PictureKind.Primary, "poster-tw"),
        series = "series-1",
        season = FakeCore.SEASON_2,
        episode = "e22",
    )

    private val glassOrchard = NewEpisodes("Glass Orchard", "S1 · E5 is available", null, "series-2", "season-21", "e15")

    @Test
    fun checks_run_every_three_hours_on_any_network_with_the_battery_not_low() {
        EpisodeChecks.start(context)
        val planned = checks(WorkInfo.State.ENQUEUED)
        assertEquals(NetworkType.CONNECTED, planned.constraints.requiredNetworkType)
        assertTrue("checked on a low battery", planned.constraints.requiresBatteryNotLow())
        assertEquals(TimeUnit.HOURS.toMillis(3), planned.periodicityInfo?.repeatIntervalMillis)
        assertTrue("checked with no network", core.checks.isEmpty())

        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(planned.id)
        val until = System.currentTimeMillis() + 10_000
        while (core.checks.isEmpty()) {
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("no check once a network is there", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    @Test
    fun the_first_check_tells_nothing() {
        core.answer = EpisodesCheck(ACCOUNT, emptyList())
        checkOnce()
        assertEquals(emptyList<Any>(), notifications)
    }

    @Test
    fun a_new_episode_of_a_followed_series_is_told_once() {
        core.answer = EpisodesCheck(ACCOUNT, listOf(tidewater()))
        checkOnce()
        val shown = told.single()
        assertEquals("Tidewater", shown.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("S2 · E2 is available", shown.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString())
        assertEquals(NewEpisodeNotices.CHANNEL, shown.channelId)
        assertTrue("no poster", shown.getLargeIcon() != null)
        assertEquals(listOf(tidewater().poster), core.posters)

        core.answer = EpisodesCheck(ACCOUNT, emptyList())
        checkOnce()
        assertEquals("told again", 1, told.size)
    }

    @Test
    fun three_episodes_of_a_series_make_one_notification() {
        core.answer = EpisodesCheck(ACCOUNT, listOf(tidewater("3 new episodes")))
        checkOnce()
        assertEquals(listOf("3 new episodes"), told.map { it.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString() })
    }

    @Test
    fun several_series_are_grouped() {
        core.answer = EpisodesCheck(ACCOUNT, listOf(tidewater(), glassOrchard))
        checkOnce()
        assertEquals(listOf("Tidewater", "Glass Orchard"), told.map { it.extras.getString(NotificationCompat.EXTRA_TITLE) })
        assertTrue("not grouped", notifications.all { it.group == NewEpisodeNotices.GROUP })
        assertEquals("no summary", 1, notifications.size - told.size)
    }

    @Test
    fun the_channel_is_new_episodes_of_default_importance() {
        NewEpisodeNotices(context)
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(NewEpisodeNotices.CHANNEL)
        assertEquals("New episodes", channel.name)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel.importance)
    }

    @Test
    fun a_tap_opens_the_series_on_the_season_of_the_episode() {
        core.answer = EpisodesCheck(ACCOUNT, listOf(tidewater()))
        checkOnce()
        val intent = shadowOf(told.single().contentIntent).savedIntent
        val tap = EpisodesTap.from(intent)
        assertEquals(Page.Series("series-1", FakeCore.SEASON_2, toNext = true), tap?.page(ACCOUNT))

        val model = SeriesModel(core, "series-1", CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, opening = FakeCore.SEASON_1)
        core.signIn(ADDRESS, USER, PASSWORD)
        model.load()
        assertEquals("not on the season of the episode", FakeCore.SEASON_1, model.season)
    }

    @Test
    fun a_tap_read_again_when_the_system_rebuilds_the_app_opens_nothing() {
        val tap = EpisodesTap(ACCOUNT, "series-1", FakeCore.SEASON_2)
        val intent = tap.intent(context)
        assertEquals(tap, EpisodesTap.opening(intent, savedInstanceState = null))
        // The system closed the app and rebuilt it: it hands the same intent again, with the saved state.
        assertNull("the series' page opened a second time", EpisodesTap.opening(intent, Bundle()))
    }

    @Test
    fun a_tap_for_another_account_than_the_one_signed_in_opens_nothing_of_it() {
        val tap = EpisodesTap(ACCOUNT, "series-1", FakeCore.SEASON_2)
        assertNull(tap.page("another-server/another-user"))
        assertNull("opened signed out", tap.page(null))
    }

    @Test
    fun signed_out_nothing_is_checked() {
        EpisodeChecks.start(context)
        checks(WorkInfo.State.ENQUEUED)
        EpisodeChecks.stop(context)
        checks(WorkInfo.State.CANCELLED)
    }

    @Test
    fun the_session_ended_by_the_server_stops_the_checks_without_a_message() {
        EpisodeChecks.start(context)
        checks(WorkInfo.State.ENQUEUED)
        core.failure = CoreException("the server ended the session: sign in again", signedOut = true)
        checkOnce()
        checks(WorkInfo.State.CANCELLED)
        assertEquals(emptyList<Any>(), notifications)
    }

    @Test
    fun a_server_out_of_reach_keeps_the_checks() {
        EpisodeChecks.start(context)
        checks(WorkInfo.State.ENQUEUED)
        core.failure = CoreException("the server cannot be reached", unreachable = true)
        checkOnce()
        checks(WorkInfo.State.ENQUEUED)
    }

    @Test
    fun the_permission_is_asked_once_unless_the_downloads_asked_it() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue("not asked at the first start", NotificationQuestion.shouldAsk(context))
        NotificationQuestion.asked(context)
        assertFalse("asked again", NotificationQuestion.shouldAsk(context))

        context.getSharedPreferences("notifications", Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("asked with the permission there", NotificationQuestion.shouldAsk(context))
    }

    @Test
    fun a_poster_is_scaled_down() {
        val big = ByteArrayOutputStream().also { Bitmap.createBitmap(1000, 1500, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val icon = scaled(big.toByteArray())
        assertTrue("not scaled down: ${icon?.width}×${icon?.height}", icon != null && maxOf(icon.width, icon.height) <= ICON_PX)
    }

    private companion object {
        const val ACCOUNT = "a1b2c3/user-1"
    }
}

/** The fake core, with the check of new episodes the tests set, and the posters asked. */
class EpisodesCore(private val core: FakeCore) : BobineCore by core {
    @Volatile
    var answer = EpisodesCheck("", emptyList())

    @Volatile
    var failure: CoreException? = null

    val checks: MutableList<Unit> = Collections.synchronizedList(mutableListOf())
    val posters: MutableList<Picture> = Collections.synchronizedList(mutableListOf())

    override fun checkNewEpisodes(): EpisodesCheck {
        checks += Unit
        failure?.let { throw it }
        return answer
    }

    override fun image(picture: Picture, width: Int): ByteArray {
        posters += picture
        return ByteArrayOutputStream().also { Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }
}
