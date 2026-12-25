package org.bobine.app

import android.Manifest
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the downloads look on a phone held upright: Play first on a film's page with Download beside
 * it, and the Downloads page with a film and a series, online and offline, whole at 360 dp wide.
 * The pages are the real app's, over downloads held in memory (invented titles), so each state
 * shows when the test says.
 */
class DownloadsLookOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /** Waits for [tag] (showing [text]); the screen is kept when it never comes, to see why. */
    private fun waitFor(tag: String, text: String? = null) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
        try {
            rule.waitUntil(30_000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            runCatching { screenshot("$tag-timeout") }
            throw timeout
        }
    }

    private fun signInTo(server: FakeServer) {
        waitFor("address")
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        waitFor("home")
    }

    /** The app again, its downloads [shown]'s: it lands on the Home, or the downloads when offline. */
    private fun appWith(shown: Downloads) {
        // A start afresh: the same content again would keep the last one's state (its page, its gate).
        val start = Any()
        rule.runOnUiThread { rule.activity.setContent { key(start) { BobineTheme { App(rule.activity.core, shown) } } } }
    }

    @Test
    fun play_comes_first_with_download_under_it() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        FakeServer(ROUTES).use { server ->
            signInTo(server)
            val shown = Shown(context.cacheDir)
            appWith(shown)
            waitFor("home")
            rule.onAllNodes(hasText(TITLE)).onFirst().performClick()
            waitFor("download", "Download")
            waitFor("play")
            val play = rule.onNodeWithTag("play").fetchSemanticsNode().boundsInRoot
            val download = rule.onNodeWithTag("download").fetchSemanticsNode().boundsInRoot
            // Play the width of the page, Download among the actions under it (#283).
            assertTrue("Play is not first, above Download: Play $play, Download $download", play.bottom <= download.top + 0.5f)
            screenshot("before")

            rule.onNodeWithTag("download").performClick()
            waitFor("download", "Queued")
            shown.set(FILM, DownloadState.Downloading, received = 588_000_000)
            waitFor("download", "42%")
            screenshot("during")
            shown.set(FILM, DownloadState.Done, received = SIZE)
            waitFor("download", "Downloaded")
            screenshot("after")
        }
    }

    @Test
    fun a_title_downloads_its_arc_follows_a_hole_at_each_third_then_the_sign_of_a_title_on_the_phone() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        FakeServer(ROUTES).use { server ->
            signInTo(server)
            val shown = Shown(context.cacheDir)
            appWith(shown)
            waitFor("home")
            rule.onAllNodes(hasText(TITLE)).onFirst().performClick()
            waitFor("download", "Download")
            rule.onNodeWithTag("download").performClick()
            waitFor("download", "Queued")
            // The ring that filled is the mark now (#346), its arc the progress.
            rule.waitUntil(30_000) { marked("download-mark") }
            for ((step, received) in listOf("20" to 280_000_000L, "50" to 700_000_000L, "75" to 1_050_000_000L)) {
                shown.set(FILM, DownloadState.Downloading, received)
                waitFor("download", "$step%")
                SystemClock.sleep(600)
                screenshot("coming-$step")
            }
            shown.set(FILM, DownloadState.Done, received = SIZE)
            waitFor("download", "Downloaded")
            rule.waitUntil(10_000) { !marked("download-mark") }
            SystemClock.sleep(600)
            screenshot("on-the-phone")
        }
    }

    @Test
    fun only_the_row_downloading_now_moves_its_holes() {
        val shown = Shown(context.cacheDir).apply { fourStates() }
        // The marks move here: the clock is driven by hand, the screen never waited idle while they do.
        StartLogo.animations = { true }
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread {
            rule.activity.setContent {
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        val scope = rememberCoroutineScope()
                        val model = remember { DownloadsModel(shown, scope) {} }
                        DownloadsScreen(model, offline = false, onBack = null, onRetry = null)
                    }
                }
            }
        }
        val ids = listOf(FILM_2, FILM, EPISODE_1, EPISODE_2)
        val until = SystemClock.uptimeMillis() + 30_000
        while (!ids.all { marked("download-mark:$it") }) {
            assertTrue("a row coming shows no mark", SystemClock.uptimeMillis() < until)
            rule.mainClock.advanceTimeByFrame()
            SystemClock.sleep(50)
        }
        rule.mainClock.advanceTimeBy(1_000)
        val marks = ids.associateWith { rule.onNodeWithTag("download-mark:$it", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow }
        // Five frames 150 ms apart: a notch is 0.85 s, its holes turning over its first 0.47 s.
        val shots = (0 until 5).map { at ->
            if (at > 0) rule.mainClock.advanceTimeBy(150)
            SystemClock.sleep(400)
            (instrumentation.uiAutomation.takeScreenshot() ?: error("no screenshot")).also { save(it, "frame-$at") }
        }
        val moved = marks.mapValues { (_, area) -> shots.zipWithNext().any { (a, b) -> differ(a, b, area) } }
        assertTrue("the row downloading does not move its holes", moved.getValue(FILM_2))
        listOf(FILM, EPISODE_1, EPISODE_2).forEach { assertFalse("a row not downloading moves: $it", moved.getValue(it)) }
        rule.runOnUiThread { rule.activity.setContent {} }
        rule.mainClock.advanceTimeByFrame()
    }

    @Test
    fun the_rows_coming_are_whole_on_a_narrow_phone_with_the_largest_font() {
        val shown = Shown(context.cacheDir).apply { fourStates() }
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = androidx.compose.ui.platform.LocalDensity.current
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                            androidx.compose.runtime.CompositionLocalProvider(
                                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 2f),
                            ) {
                                val scope = rememberCoroutineScope()
                                val model = remember { DownloadsModel(shown, scope) {} }
                                DownloadsScreen(model, offline = false, onBack = null, onRetry = null)
                            }
                        }
                    }
                }
            }
        }
        rule.waitUntil(30_000) { marked("download-mark:$FILM_2") }
        SystemClock.sleep(1_000)
        screenshot("narrow-largest-font")
        val width = with(rule.density) { NARROW.dp.toPx() }
        listOf("download-mark:$FILM_2", "pause:$FILM_2", "remove:$FILM_2").forEach { tag ->
            val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("$tag is cut: $node in $width", node.left >= 0f && node.right <= width + 0.5f && node.width > 1f)
        }
        val row = rule.onNodeWithTag("download:$FILM_2").fetchSemanticsNode().boundsInRoot
        val mark = rule.onNodeWithTag("download-mark:$FILM_2", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the mark leaves its row: $mark in $row", mark.top >= row.top - 0.5f && mark.bottom <= row.bottom + 0.5f)
    }

    @org.junit.After
    fun still() {
        StartLogo.animations = { false }
        rule.mainClock.autoAdvance = true
    }

    /** Whether a mark tagged [tag] is there: a row's or a button's, merged into what is pressed. */
    private fun marked(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Whether a pixel of [area] changed from [a] to [b]. */
    private fun differ(a: Bitmap, b: Bitmap, area: androidx.compose.ui.geometry.Rect): Boolean {
        for (y in area.top.toInt().coerceAtLeast(0) until area.bottom.toInt().coerceAtMost(minOf(a.height, b.height))) {
            for (x in area.left.toInt().coerceAtLeast(0) until area.right.toInt().coerceAtMost(minOf(a.width, b.width))) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) return true
            }
        }
        return false
    }

    @Test
    fun the_downloads_page_shows_a_film_and_a_series_online_and_offline() {
        FakeServer(ROUTES).use { server ->
            signInTo(server)
            val shown = Shown(context.cacheDir).apply { fill() }
            appWith(shown)
            waitFor("home")
            openDownloads()
            waitFor("download:$FILM")
            waitFor("space", "used")
            screenshot("online")

            rule.onNodeWithTag("download:$FILM").performClick()
            waitFor("downloaded-title")
            waitFor("downloaded-play")
            screenshot("title")
            rule.onNodeWithTag("back").performClick()
            waitFor("download:$FILM")

            // No server: the app opens on the downloads, and says so.
            shown.answers = false
            appWith(shown)
            waitFor("offline")
            waitFor("download:$EPISODE_1")
            screenshot("offline")
        }
    }

    @Test
    fun no_server_no_similar_titles_on_a_downloaded_titles_page() {
        FakeServer(ROUTES).use { server ->
            signInTo(server)
            val shown = Shown(context.cacheDir).apply { fill() }
            shown.answers = false
            appWith(shown)
            waitFor("offline")
            waitFor("download:$FILM")
            rule.onNodeWithTag("download:$FILM").performClick()
            waitFor("downloaded-title")
            waitFor("downloaded-play")
            assertFalse(
                "a downloaded title's page with no server shows similar titles",
                rule.onAllNodes(hasTestTag("similar")).fetchSemanticsNodes().isNotEmpty() || rule.onAllNodes(hasText("Similar titles")).fetchSemanticsNodes().isNotEmpty(),
            )
        }
    }

    @Test
    fun a_downloaded_titles_page_is_a_films_page() {
        FakeServer(ROUTES).use { server ->
            signInTo(server)
            val shown = Shown(context.cacheDir).apply { fill() }
            appWith(shown)
            waitFor("home")
            openDownloads()
            waitFor("download:$FILM")
            rule.onNodeWithTag("download:$FILM").performClick()
            waitFor("downloaded-title")
            waitFor("downloaded-play")
            // Its logo kept with it, in place of its name.
            val logo = runCatching { rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("title-logo")).fetchSemanticsNodes().isNotEmpty() } }.isSuccess
            assertTrue("the downloaded film's page shows no logo", logo)
            SystemClock.sleep(800)
            screenshot("page")
            // One wide Play, as on a film's page (#309), then its actions under it: Downloaded.
            val page = rule.onNodeWithTag("downloaded-title").fetchSemanticsNode().boundsInRoot
            val play = rule.onNodeWithTag("downloaded-play").fetchSemanticsNode().boundsInRoot
            val margins = with(rule.density) { 32.dp.toPx() }
            assertTrue("Play is not the page's width: $play in $page", play.width >= page.width - margins - 1f)
            val actions = runCatching {
                rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("download") and hasText("Downloaded", substring = true)).fetchSemanticsNodes().isNotEmpty() }
            }.isSuccess
            assertTrue("the page has no Downloaded among its actions", actions)
            val downloaded = rule.onNodeWithTag("download").fetchSemanticsNode().boundsInRoot
            assertTrue("Downloaded is not under Play: Play $play, Downloaded $downloaded", play.bottom <= downloaded.top + 0.5f)
            assertFalse("the page keeps its own Remove", rule.onAllNodes(hasTestTag("downloaded-remove")).fetchSemanticsNodes().isNotEmpty())

            // Its press offers the removal, as on a film's page.
            rule.onNodeWithTag("download").performClick()
            waitFor("download-choices")
            waitFor("download-remove")
            SystemClock.sleep(800)
            screenshot("sheet")
            rule.onNodeWithTag("download-remove").performClick()
            rule.waitUntil(10_000) { shown.rows.none { it.id == FILM } && rule.onAllNodes(hasTestTag("downloaded-title")).fetchSemanticsNodes().isEmpty() }
            waitFor("download:$FILM_2")
            screenshot("removed")
        }
    }

    @Test
    fun the_offline_header_fits_a_narrow_phone() {
        val shown = Shown(context.cacheDir).apply { fill() }
        rule.runOnUiThread {
            rule.activity.setContent {
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                            val scope = rememberCoroutineScope()
                            val model = remember { DownloadsModel(shown, scope) {} }
                            DownloadsScreen(model, offline = true, onBack = null, onRetry = {})
                        }
                    }
                }
            }
        }
        waitFor("space", "used")
        waitFor("offline")
        // Found in the semantics tree, the page may not be drawn yet.
        SystemClock.sleep(1_000)
        screenshot("narrow")
        val width = with(rule.density) { NARROW.dp.toPx() }
        listOf("downloads-title", "offline", "space", "retry").forEach { whole(it, width) }
    }

    /** The node [tag] lies whole inside [width], its text on one line, nothing cut. */
    private fun whole(tag: String, width: Float) {
        val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
        val bounds = node.boundsInRoot
        assertTrue("$tag is cut: $bounds in $width", bounds.left >= 0f && bounds.right <= width + 0.5f && bounds.width > 1f)
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        // The line itself, not the paragraph's box: a text free to be as wide as it likes is laid
        // out on the whole width it was offered.
        layouts.forEach {
            assertEquals("$tag wraps", 1, it.lineCount)
            assertFalse("$tag is ellipsized", it.isLineEllipsized(0))
            assertTrue("$tag is cut: its line ends at ${it.getLineRight(0)} in ${it.size}", it.getLineRight(0) <= it.size.width + 0.5f)
            assertTrue("$tag is cut in height: ${it.size}", it.size.height >= it.getLineBottom(0) - 0.5f)
        }
    }

    /** Downloads in memory, as the pages show them: invented titles, posters drawn here. */
    private class Shown(private val folder: File) : Downloads {
        val rows: MutableList<DownloadRow> = java.util.concurrent.CopyOnWriteArrayList()

        @Volatile
        var answers = true

        private fun image(name: String, width: Int, height: Int, color: Int): String =
            File(folder, name).also { file ->
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(color)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }.path

        private fun line(
            id: String,
            title: String,
            caption: String?,
            state: DownloadState,
            received: Long,
            poster: String?,
            series: Pair<Int, Int>? = null,
            watched: Boolean = false,
        ) = DownloadRow(
            id = id,
            title = title,
            caption = caption,
            series = series?.let { SERIES },
            seriesTitle = series?.let { "Tide Tales" },
            season = series?.first,
            episode = series?.second,
            state = state,
            received = received,
            size = SIZE,
            poster = poster,
            watched = watched,
            gone = false,
            update = false,
            version = SOURCE,
            versionName = "1080p",
            playable = state == DownloadState.Done,
        )

        /** A film ready, another coming, a series' episodes: one watched, one paused. */
        fun fill() {
            val harbour = image("look-harbour.png", 300, 450, Color.rgb(70, 92, 110))
            val wolves = image("look-wolves.png", 300, 450, Color.rgb(110, 82, 70))
            val tides = image("look-tides.png", 300, 450, Color.rgb(64, 104, 88))
            rows += line(FILM, TITLE, "2024", DownloadState.Done, SIZE, harbour)
            rows += line(FILM_2, "Lone Wolves of the Northern Coast", "2019", DownloadState.Downloading, 588_000_000, wolves)
            rows += line(EPISODE_1, "Ahoy", "S1 · E1", DownloadState.Done, SIZE, tides, series = 1 to 1, watched = true)
            rows += line(EPISODE_2, "Low Water", "S1 · E2", DownloadState.Paused("Paused"), 210_000_000, tides, series = 1 to 2)
        }

        /** One row coming, one queued, one paused, one failed. */
        fun fourStates() {
            val wolves = image("look-wolves.png", 300, 450, Color.rgb(110, 82, 70))
            val tides = image("look-tides.png", 300, 450, Color.rgb(64, 104, 88))
            rows += line(FILM_2, "Lone Wolves of the Northern Coast", "2019", DownloadState.Downloading, 588_000_000, wolves)
            rows += line(FILM, TITLE, "2024", DownloadState.Queued, 0, null)
            rows += line(EPISODE_1, "Ahoy", "S1 · E1", DownloadState.Paused("Paused"), 980_000_000, tides, series = 1 to 1)
            rows += line(EPISODE_2, "Low Water", "S1 · E2", DownloadState.Failed("The server stopped answering"), 210_000_000, tides, series = 1 to 2)
        }

        fun set(id: String, state: DownloadState, received: Long) {
            synchronized(rows) {
                val at = rows.indexOfFirst { it.id == id }
                rows[at] = rows[at].copy(state = state, received = received, playable = state == DownloadState.Done)
            }
        }

        override fun page() = DownloadsPage(rows.toList(), rows.toList().sumOf { it.received }, 41_800_000_000)

        override fun status(id: String) = rows.toList().firstOrNull { it.id == id }

        override fun downloadFilm(id: String, version: String?) {
            rows += line(id, TITLE, "2024", DownloadState.Queued, 0, null)
        }

        override fun downloadEpisode(id: String, version: String?) = downloadFilm(id, version)

        override fun downloadSeason(series: String, season: String) = 0

        override fun downloadNext(series: String, count: Int) = 0

        override fun run(stop: Stop) = RunEnd.FINISHED

        override fun pause(id: String) = set(id, DownloadState.Paused("Paused"), status(id)!!.received)

        override fun resume(id: String) = set(id, DownloadState.Queued, status(id)!!.received)

        override fun startUpdate(id: String) = set(id, DownloadState.Queued, 0)

        override fun remove(id: String) {
            rows.removeAll { it.id == id }
        }

        override fun recordPlay(id: String, positionMs: Long, ended: Boolean) = Unit

        override fun sync() = true

        override fun serverAnswers() = answers

        override fun play(id: String, offline: Boolean): ServerPlayback = throw CoreException("no play in these tests")

        override fun title(id: String): DownloadedTitle? = status(id)?.let {
            DownloadedTitle(
                it.id,
                it.title,
                "2024 · 1h 50m",
                "A lighthouse keeper finds a boat with no crew, and a logbook that ends tomorrow.",
                it.poster,
                image("look-backdrop.png", 1280, 720, Color.rgb(52, 70, 86)),
                it.watched,
                // The film's logo was kept with it (#373): its page shows it, the server or not.
                logo = if (it.id == FILM) image("look-logo.png", 600, 160, Color.rgb(0xEC, 0xE5, 0xD8)) else null,
            )
        }
    }

    private companion object {
        const val NARROW = 360
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILMS = "11111111111111111111111111111111"
        const val FILM = "f0000000000000000000000000000001"
        const val FILM_2 = "f0000000000000000000000000000002"
        const val SERIES = "50000000000000000000000000000001"
        const val EPISODE_1 = "e0000000000000000000000000000011"
        const val EPISODE_2 = "e0000000000000000000000000000012"
        const val SOURCE = "5a000000000000000000000000000001"
        const val TITLE = "The Invented Harbour"
        const val SIZE = 1_400_000_000L

        fun png(): ByteArray {
            val bitmap = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.rgb(70, 92, 110))
            return java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        val CARD = """{"Id":"$FILM","Name":"$TITLE","Type":"Movie","ProductionYear":2024,"RunTimeTicks":66000000000,"ImageTags":{"Primary":"p-$FILM"}}"""

        /** What Jellyfin answers, invented. */
        val ROUTES: Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[{"Name":"Films","Id":"$FILMS","CollectionType":"movies","Type":"CollectionFolder"}],"TotalRecordCount":1}""",
            "/Sessions/Logout" to "",
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[$CARD]",
            "/Items/$FILM" to """{"Name":"$TITLE","Id":"$FILM","Type":"Movie","ProductionYear":2024,"RunTimeTicks":66000000000,"CanDownload":true,"Overview":"A lighthouse keeper finds a boat with no crew.","ImageTags":{"Primary":"p-$FILM"},"UserData":{"Played":false,"PlaybackPositionTicks":0},"MediaSources":[{"Id":"$SOURCE","Name":"$TITLE","Container":"mkv","Size":$SIZE,"ETag":"invented-1","MediaStreams":[{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080},{"Type":"Audio","Index":1,"Codec":"aac","Language":"eng"}]}]}""",
            "/Items/$FILM/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$FILM/Images/Primary" to png(),
            "/MediaSegments/$FILM" to """{"Items":[]}""",
        )
    }
}
