package org.bobine.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Collections
import org.bobine.core.CoreException
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.DownloadedTitle
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage
import org.bobine.core.RunEnd
import org.bobine.core.ServerPlayback
import org.bobine.core.Stop
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Watched downloads that remove themselves (#299), in the real app at 360 dp wide: the switch's
 * question, the setting on with its days, and the Downloads page saying when a watched one goes.
 * The downloads are held in memory (invented titles), so each state shows when the test says.
 */
class WatchedRemovalOnTheEmulatorTest : EmulatorTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun off() = WatchedRemoval.turn(context, false)

    @After
    fun offAgain() {
        WatchedRemoval.turn(context, false)
        WatchedRemoval.choose(context, WatchedRemoval.FIRST_DAYS)
    }

    /** Waits for [tag] (showing [text]); the screen is kept when it never comes, to see why. */
    private fun waitFor(tag: String, text: String? = null) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
        try {
            // A line inside a row's click is merged into it: its tag is in the unmerged tree.
            rule.waitUntil(30_000) { rule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            // No colon in an artifact's file name.
            runCatching { screenshot("${tag.replace(':', '-')}-timeout") }
            throw timeout
        }
    }

    private fun waitForText(text: String) {
        try {
            rule.waitUntil(30_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            runCatching { screenshot("text-timeout") }
            throw timeout
        }
    }

    /** The app afresh, 360 dp wide, its downloads [shown]'s. */
    private fun narrowAppWith(shown: Downloads) {
        val start = Any()
        rule.runOnUiThread {
            rule.activity.setContent {
                key(start) {
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) { App(rule.activity.core, shown) }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun the_switch_asks_first_then_the_downloads_page_says_when_a_watched_one_goes() {
        FakeServer(ROUTES).use { server ->
            waitFor("address")
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            waitFor("home")

            val shown = Shown(context.cacheDir).apply { fill() }
            narrowAppWith(shown)
            waitFor("menu")
            rule.onNodeWithTag("menu").performClick()
            waitFor("settings-menu")
            rule.onNodeWithTag("settings-menu").performClick()
            waitFor("settings-page")
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("remove-by-themselves"))
            rule.onNodeWithTag("remove-by-themselves").performClick()
            waitForText("1 watched download goes now.")
            SystemClock.sleep(800)
            screenshot("question")

            rule.onNodeWithTag("remove-by-themselves-confirm").performClick()
            waitFor("remove-after-7")
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("remove-after-30"))
            SystemClock.sleep(800)
            screenshot("setting-on")
            // The watched film due now went once the viewer said yes; the others stay.
            rule.waitUntil(10_000) { shown.ids() == listOf(FILM, EPISODE) }
            assertEquals(listOf(FILM, EPISODE), shown.ids())

            narrowAppWith(shown)
            waitFor("home")
            rule.onNodeWithTag("place-downloads").performClick()
            waitFor("leaving:$EPISODE", "Removed in 3 days")
            SystemClock.sleep(800)
            screenshot("downloads")
        }
    }

    /** Downloads in memory: a film not watched, a watched film due now, a watched episode due in 3 days. */
    private class Shown(private val folder: File) : Downloads {
        val rows: MutableList<DownloadRow> = Collections.synchronizedList(mutableListOf())
        private val going: MutableMap<String, Int> = Collections.synchronizedMap(mutableMapOf())

        fun ids() = synchronized(rows) { rows.map { it.id } }

        private fun poster(name: String, color: Int): String = File(folder, name).also { file ->
            val bitmap = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(color)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.path

        private fun line(id: String, title: String, caption: String, poster: String, watched: Boolean, episode: Int? = null) = DownloadRow(
            id = id,
            title = title,
            caption = caption,
            series = episode?.let { SERIES },
            seriesTitle = episode?.let { "Tide Tales" },
            season = episode?.let { 1 },
            episode = episode,
            state = DownloadState.Done,
            received = SIZE,
            size = SIZE,
            poster = poster,
            watched = watched,
            gone = false,
            update = false,
            version = SOURCE,
            versionName = "1080p",
            playable = true,
        )

        fun fill() {
            rows += line(FILM, "The Invented Harbour", "2024", poster("removal-harbour.png", Color.rgb(70, 92, 110)), watched = false)
            rows += line(DUE, "The Salt Archive", "2016", poster("removal-salt.png", Color.rgb(110, 82, 70)), watched = true)
            rows += line(EPISODE, "Ahoy", "S1 · E1", poster("removal-tides.png", Color.rgb(64, 104, 88)), watched = true, episode = 1)
            going += mapOf(DUE to 0, EPISODE to 3)
        }

        override fun leaving(days: Int): Map<String, Int> = synchronized(going) { going.toMap() }

        override fun removeWatched(days: Int): Int {
            val due = synchronized(going) { going.filterValues { it == 0 }.keys.toList().also { it.forEach(going::remove) } }
            rows.removeAll { it.id in due }
            return due.size
        }

        override fun page() = synchronized(rows) { DownloadsPage(rows.toList(), rows.sumOf { it.received }, 41_800_000_000) }

        override fun status(id: String) = synchronized(rows) { rows.firstOrNull { it.id == id } }

        override fun downloadFilm(id: String, version: String?) = Unit

        override fun downloadEpisode(id: String, version: String?) = Unit

        override fun downloadSeason(series: String, season: String) = 0

        override fun downloadNext(series: String, count: Int) = 0

        override fun run(stop: Stop) = RunEnd.FINISHED

        override fun pause(id: String) = Unit

        override fun resume(id: String) = Unit

        override fun startUpdate(id: String) = Unit

        override fun remove(id: String) {
            rows.removeAll { it.id == id }
        }

        override fun recordPlay(id: String, positionMs: Long, ended: Boolean) = Unit

        override fun sync() = true

        override fun serverAnswers() = true

        override fun play(id: String, offline: Boolean): ServerPlayback = throw CoreException("no play in these tests")

        override fun title(id: String): DownloadedTitle? = null
    }

    private companion object {
        const val NARROW = 360
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILM = "f0000000000000000000000000000001"
        const val DUE = "f0000000000000000000000000000003"
        const val SERIES = "50000000000000000000000000000001"
        const val EPISODE = "e0000000000000000000000000000011"
        const val SOURCE = "5a000000000000000000000000000001"
        const val SIZE = 1_400_000_000L

        /** What Jellyfin answers, invented: a server with nothing in it. */
        val ROUTES: Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[],"TotalRecordCount":0}""",
            "/Sessions/Logout" to "",
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[]",
        )
    }
}
