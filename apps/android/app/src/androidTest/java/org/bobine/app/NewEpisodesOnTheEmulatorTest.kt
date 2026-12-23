package org.bobine.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import org.bobine.core.EpisodesCheck
import org.bobine.core.NewEpisodes
import org.bobine.core.Picture
import org.bobine.core.PictureKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The notifications of new episodes as the phone shows them (#243): one per series, grouped, the
 * series' name, what it gained and its poster, scaled down from the bytes the core gives.
 */
class NewEpisodesOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    /** A poster as the server sends one, larger than a notification shows: a dusk gradient. */
    private val poster: ByteArray = Bitmap.createBitmap(600, 900, Bitmap.Config.ARGB_8888).let { bitmap ->
        Canvas(bitmap).drawPaint(
            Paint().apply { shader = LinearGradient(0f, 0f, 0f, 900f, Color.rgb(32, 58, 96), Color.rgb(222, 150, 84), Shader.TileMode.CLAMP) },
        )
        ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @After
    fun closeTheShade() {
        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        manager.cancelAll()
    }

    @Test
    fun new_episodes_show_one_notification_per_series_with_its_poster() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val check = EpisodesCheck(
            "a1b2c3/user-1",
            listOf(
                NewEpisodes("Tidewater", "S1 · E4 is available", Picture("series-1", PictureKind.Primary, "poster-tw"), "series-1", "season-11", "e14"),
                NewEpisodes("Glass Orchard", "3 new episodes", Picture("series-2", PictureKind.Primary, "poster-go"), "series-2", "season-21", "e21"),
            ),
        )
        NewEpisodeNotices(context).show(check) { poster }
        // The system posts them after `notify` has returned.
        val until = SystemClock.uptimeMillis() + 10_000
        while (titles() != TITLES && SystemClock.uptimeMillis() < until) SystemClock.sleep(50)
        assertEquals(TITLES, titles())

        instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
        SystemClock.sleep(2_000)
        screenshot("shade")
    }

    /** The titles of the notifications of new episodes the phone shows now. */
    private fun titles(): Set<String> = manager.activeNotifications
        .filter { it.notification.channelId == NewEpisodeNotices.CHANNEL && it.notification.group == NewEpisodeNotices.GROUP }
        .mapNotNull { it.notification.extras.getString("android.title") }
        .toSet()

    private companion object {
        val TITLES = setOf("Tidewater", "Glass Orchard", "New episodes")
    }
}
