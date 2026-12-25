package org.bobine.app

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasNoClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.logo
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.BELL_TOWER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FIRST_LIGHT
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_1
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_2
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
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
 * The film's and the series' pages laid out anew (#283), in the real app over the real Rust core,
 * a fake server inside the test (the browsing test's invented titles) and downloads held in
 * memory, at 360 dp wide, with the normal font and with Android's largest. A screenshot of each
 * state a reviewer should see.
 */
class TitlePagesOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun bounds(tag: String): Rect = rule.onAllNodesWithTag(tag).onFirst().fetchSemanticsNode().boundsInRoot

    private fun px(dp: Int) = with(rule.density) { dp.dp.toPx() }

    /**
     * The playback [report] says the title plays from its start: the first one is sent once the
     * film is loaded, so a few seconds in, inside the 20 seconds of the file served, far from where
     * the viewer stopped (0:20:00 for the film, 0:12:00 for the episode).
     */
    private fun fromTheStart(report: Pair<String, String>): Boolean =
        (Regex("\"PositionTicks\":\\s*(\\d+)").find(report.second)?.groupValues?.get(1)?.toLong() ?: -1) in 0 until 200_000_000

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** The app again, [NARROW] wide, its font [scale] times the normal one, over [downloads]. */
    private fun narrow(downloads: Downloads, scale: Float = 1f) {
        val start = Any()
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                key(start) {
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                                    App(rule.activity.core, downloads)
                                }
                            }
                        }
                    }
                }
            }
        }
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    private fun openFilm() {
        tap("Films")
        assertTrue("the films' grid never showed", waitUntil { rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().isNotEmpty() })
        rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
        assertTrue("the film's page never showed", waitForTag("film") && waitForTag("play"))
    }

    private fun openSeries() {
        tap("Series")
        assertTrue("the series' grid never showed", waitUntil { rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().isNotEmpty() })
        rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
        assertTrue("the series' page never showed", waitForTag("series") && waitForTag("play"))
    }

    /**
     * The series' page scrolled to an episode's download mark, once its episodes came: a scroll
     * tried before they are there fails, and the mark below the fold is then never composed.
     */
    private fun scrollToMark() {
        waitUntil { runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("episode-download")) }.isSuccess }
    }

    /** Back, sent to the window in front: a sheet's own. */
    private fun pressBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        idle()
    }

    private fun description(tag: String): String? =
        rule.onAllNodesWithTag(tag).onFirst().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()

    /** The node [tag] lies whole inside [width], at least a thumb (48 dp) each way. */
    private fun thumbWide(tag: String, width: Float) {
        val box = bounds(tag)
        assertTrue("$tag is not a thumb wide: $box", box.width >= px(48) - 0.5f && box.height >= px(48) - 0.5f)
        assertTrue("$tag is cut: $box in $width", box.left >= -0.5f && box.right <= width + 0.5f)
    }

    /** [label] is drawn whole inside the action [tag], itself inside [width]. */
    private fun whole(tag: String, label: String, width: Float, shrinks: Boolean = true) {
        val action = bounds(tag)
        assertTrue("$tag is cut: $action in $width", action.left >= -0.5f && action.right <= width + 0.5f)
        val text = rule.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
        assertTrue("$label lies outside $tag: $text in $action", text.left >= action.left - 0.5f && text.right <= action.right + 0.5f && text.width > 1f)
        if (!shrinks) return
        // An action's word shrinks if it must, never cut: `Downloa` is no word.
        val layout = mutableListOf<TextLayoutResult>()
        rule.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).onFirst()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
        // The layout given to the test is laid out again at the column's width: a name drawn
        // narrower than its column, at its line's size, reads there as overflowing. Cut is a word
        // broken onto a second line, or a line wider than the text drawn.
        val laid = layout.first()
        val drawn = laid.getLineRight(0) - laid.getLineLeft(0)
        assertFalse("$label is cut in $tag: ${laid.lineCount} lines, $drawn wide in $text", laid.multiParagraph.didExceedMaxLines || drawn > text.width + 0.5f)
    }

    @Test
    fun play_is_the_pages_one_large_button() {
        FakeServer(FOUR_ACTIONS, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            val width = px(NARROW)
            val play = bounds("play")
            assertTrue("Play does not take the width: $play in $width", play.width >= width - px(32) - 1f)
            assertTrue("Play is not a thumb high: $play", play.height >= px(48) - 0.5f)
            listOf("my-list", "watched", "start-over", "trailer", "download").forEach { tag ->
                assertTrue("$tag is not under Play", bounds(tag).top >= play.bottom - 0.5f)
            }
            // Started: its progress just above Play, with the time left.
            assertTrue("the film's progress is not above Play", tagged("progress") && bounds("progress").bottom <= play.top + 0.5f)
            assertTrue("the progress does not say the time left", shown("left"))
            SystemClock.sleep(800)
            screenshot("film-started")

            rule.onNodeWithTag("back").performClick()
            rule.onNodeWithTag("back").performClick()
            openSeries()
            val main = bounds("play")
            assertTrue("the series' main button does not take the width: $main", main.width >= width - px(32) - 1f)
            assertTrue("the series' main button is not Resume S2 · E1", shown("Resume S2 · E1"))
            listOf("my-list", "trailer", "download").forEach { tag ->
                assertTrue("the series' $tag is not under its main button", bounds(tag).top >= main.bottom - 0.5f)
            }
            SystemClock.sleep(800)
            screenshot("series")
        }
    }

    /**
     * Resume and the film's progress are in the brand's red (#376), read on the screen: Resume a
     * little inside its rounded left end, away from its play mark, the progress at its start.
     */
    @Test
    fun play_and_the_progress_are_in_the_brands_red() {
        FakeServer(FOUR_ACTIONS, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            assertTrue("the film's progress never showed", waitForTag("progress"))
            SystemClock.sleep(800)
            val shot = screenshot("film-red").copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            val play = rule.onAllNodesWithTag("play").onFirst().fetchSemanticsNode().boundsInWindow
            val progress = rule.onAllNodesWithTag("progress").onFirst().fetchSemanticsNode().boundsInWindow
            assertRed("Resume", shot.getPixel((play.left + px(6)).toInt(), play.center.y.toInt()))
            assertRed("the film's progress", shot.getPixel((progress.left + px(2)).toInt(), progress.center.y.toInt()))
        }
    }

    /** [pixel] is the brand's red, #F45246, near enough for a screenshot's rounding. */
    private fun assertRed(what: String, pixel: Int) {
        val near = { a: Int, b: Int -> abs(a - b) <= 12 }
        assertTrue(
            "$what is not the brand's red #f45246: #${Integer.toHexString(pixel)}",
            near(android.graphics.Color.red(pixel), 0xF4) && near(android.graphics.Color.green(pixel), 0x52) && near(android.graphics.Color.blue(pixel), 0x46),
        )
    }

    @Test
    fun a_film_not_started_shows_no_progress() {
        val fresh = FOUR_ACTIONS + mapOf("/Items/$HARBOUR" to FOUR_ACTIONS.getValue("/Items/$HARBOUR").toString().replace("\"PlaybackPositionTicks\":12000000000", "\"PlaybackPositionTicks\":0"))
        FakeServer(fresh, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            assertTrue("a film not started does not offer Play", waitUntil { rule.onAllNodes(hasText("Play") and hasAnyAncestor(hasTestTag("play")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() })
            assertFalse("a film not started shows a progress", tagged("progress"))
            assertFalse("a film not started offers to start over", tagged("start-over"))
            SystemClock.sleep(800)
            screenshot("film-not-started")
        }
    }

    @Test
    fun the_actions_share_one_line() {
        FakeServer(FOUR_ACTIONS, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            // Started: Start over beside the others (#308), five actions.
            val tags = listOf("my-list", "watched", "start-over", "trailer", "download")
            assertTrue("the film has not its five actions", tags.all { waitForTag(it) })
            val boxes = tags.map { bounds(it) }
            assertTrue("the actions are not on one line: $boxes", boxes.all { abs(it.top - boxes[0].top) < 1f })
            assertTrue("the actions are not equal columns: $boxes", boxes.all { abs(it.width - boxes[0].width) < 2f })
            assertTrue("the actions do not fill the line: $boxes", boxes.last().right - boxes.first().left >= px(NARROW) - px(32) - 2f)
            SystemClock.sleep(800)
            screenshot("actions-360")

            narrow(Held(), LARGEST_FONT)
            openFilm()
            runCatching { rule.onNodeWithTag("film-actions").performScrollTo() }
            SystemClock.sleep(800)
            screenshot("actions-largest-font")
            val width = px(NARROW)
            whole("my-list", "Favorite", width)
            whole("watched", "Watched", width)
            whole("start-over", "Start over", width)
            whole("trailer", "Trailer", width)
            whole("download", "Download", width)
            // Play's own word is the button's, at the theme's size: only its box is measured.
            whole("play", "Resume", width, shrinks = false)
        }
    }

    @Test
    fun the_tracks_open_in_a_sheet() {
        FakeServer(ROUTES + mapOf("/Items/$HARBOUR" to MANY_TRACKS), token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            // One version: the facts name it, the line says its tracks.
            assertTrue("the facts do not name the one version", waitUntil { rule.onAllNodes(hasTestTag("facts") and hasText("1080p", substring = true)).fetchSemanticsNodes().isNotEmpty() })
            runCatching { rule.onNodeWithTag("tracks").performScrollTo() }
            assertTrue("the page does not say its tracks in one line", waitFor("Audio and subtitles") && shown("AAC 5.1 · 12 subtitles"))
            assertFalse("the tracks are listed on the page", shown("Subtitles"))
            SystemClock.sleep(600)
            screenshot("tracks-line")
            rule.onNodeWithTag("tracks").performClick()
            assertTrue("the line opens no sheet", waitForTag("tracks-sheet"))
            assertTrue("the sheet has no Audio", shown("Audio") && shown("Subtitles"))
            // The language on the left, the format on the right.
            val language = rule.onAllNodes(hasText("English") and hasAnyAncestor(hasTestTag("tracks-sheet")), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
            val format = rule.onAllNodes(hasText("AAC 5.1") and hasAnyAncestor(hasTestTag("tracks-sheet")), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
            assertTrue("the format is not right of the language: $language, $format", format.left > language.right && abs(format.center.y - language.center.y) < 2f)
            SystemClock.sleep(800)
            screenshot("tracks-sheet")
            // Many tracks: the sheet scrolls to the last one.
            rule.onNodeWithTag("tracks-sheet").performScrollToNode(hasText("Russian"))
            rule.onAllNodes(hasText("Russian") and hasAnyAncestor(hasTestTag("tracks-sheet")), useUnmergedTree = true).onFirst().assertIsDisplayed()
            SystemClock.sleep(600)
            screenshot("tracks-sheet-scrolled")
        }
    }

    @Test
    fun a_version_is_chosen_in_the_sheet() {
        val held = Held()
        // The film the server streams: the test APK's, as the player's tests play it.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val served = File(instrumentation.targetContext.cacheDir, "harbour.mkv")
        instrumentation.context.assets.open("film-4x3-h264.mkv").use { from -> served.outputStream().use { from.copyTo(it) } }
        FakeServer(ROUTES + FILM_DOWNLOADABLE, files = mapOf("/Videos/$HARBOUR/stream" to served), token = TOKEN).use { server ->
            signIn(server)
            narrow(held)
            openFilm()
            runCatching { rule.onNodeWithTag("tracks").performScrollTo() }
            assertTrue("the line does not say the version chosen", waitFor("4K HDR10 · 2 audio tracks · 1 subtitle"))
            rule.onNodeWithTag("tracks").performClick()
            assertTrue("the sheet does not start with the versions", waitForTag("tracks-sheet") && waitForTag("version"))
            val first = bounds("version")
            val audio = rule.onAllNodes(hasText("Audio") and hasAnyAncestor(hasTestTag("tracks-sheet")), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
            assertTrue("the versions are not first in the sheet: $first, $audio", first.bottom <= audio.top + 0.5f)
            assertTrue("the sheet shows the chosen version's tracks", shown("TrueHD 7.1"))
            SystemClock.sleep(800)
            screenshot("versions-sheet")
            rule.onAllNodes(hasText("1080p") and hasAnyAncestor(hasTestTag("tracks-sheet"))).onFirst().performClick()
            assertTrue("the sheet does not follow the choice", waitUntil { shown("AAC 2.0") && !shown("TrueHD 7.1") })
            SystemClock.sleep(600)
            screenshot("versions-sheet-chosen")
            pressBack()
            assertTrue("the sheet did not close", waitUntil { !tagged("tracks-sheet") })
            assertTrue("the line does not follow the choice", waitFor("1080p · AAC 2.0 · No subtitles"))
            SystemClock.sleep(600)
            screenshot("version-chosen")

            // Download follows the choice.
            rule.onNodeWithTag("download").performScrollTo().performClick()
            assertTrue("Download did not queue the version chosen", waitUntil { held.calls.contains("film $HARBOUR $SOURCE_1080") })

            // So does Start over, which plays it from its start at once (#308): the server is asked
            // for the version chosen, and told it plays from 0.
            rule.onNodeWithTag("start-over").performScrollTo().performClick()
            assertTrue(
                "Start over did not play the version chosen",
                waitUntil(30_000) { server.reports.toList().any { it.first == "/Sessions/Playing" && it.second.contains(SOURCE_1080) } },
            )
            assertFalse("Start over asked where to start", shown("From the start"))
            val begun = server.reports.toList().first { it.first == "/Sessions/Playing" }
            assertTrue("Start over did not play from the start: ${begun.second}", fromTheStart(begun))
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            idle()
        }
    }

    @Test
    fun a_films_page_opens_on_the_version_downloaded() {
        // The film on the phone in its second version, 1080p: the server's first is 4K HDR10.
        val held = Held().apply { set(HARBOUR, DownloadState.Done, SIZE, version = SOURCE_1080) }
        FakeServer(ROUTES + FILM_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(held)
            openFilm()
            runCatching { rule.onNodeWithTag("tracks").performScrollTo() }
            assertTrue("the page does not open on the version on the phone", waitFor("1080p · AAC 2.0 · No subtitles"))
            rule.onNodeWithTag("tracks").performClick()
            assertTrue("the sheet does not say which version is on the phone", waitForTag("tracks-sheet") && waitFor("On this phone"))
            // Beside 1080p, and only there.
            assertEquals("not beside its version", 1, rule.onAllNodes(hasTestTag("version") and hasText("On this phone")).fetchSemanticsNodes().size)
            assertEquals("beside the wrong version", 1, rule.onAllNodes(hasTestTag("version") and hasText("1080p") and hasText("On this phone")).fetchSemanticsNodes().size)
            SystemClock.sleep(800)
            screenshot("versions-sheet-on-phone")
            pressBack()
            assertTrue("the sheet did not close", waitUntil { !tagged("tracks-sheet") })

            // Play plays the file, online too: the server is asked for no stream.
            rule.onNodeWithTag("play").performScrollTo().performClick()
            assertTrue("Play did not play the file on the phone", waitUntil { held.calls.contains("play $HARBOUR") })
            assertFalse("the server was asked for the film", server.requests.toList().any { it.contains("/Items/$HARBOUR/PlaybackInfo") })
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            idle()
        }
    }

    @Test
    fun a_long_overview_unfolds() {
        FakeServer(ROUTES + mapOf("/Items/$HARBOUR" to HARBOUR_DETAIL.replace("A lighthouse keeper finds a boat with no crew.", LONG_OVERVIEW)), token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            assertTrue("the film shows no overview", waitForTag("overview"))
            val folded = bounds("overview").height
            val line = with(rule.density) { 14.sp.toPx() }
            assertTrue("a long overview is not three lines: $folded", folded > 2.5f * line && folded < 5f * line)
            SystemClock.sleep(600)
            screenshot("overview-folded")
            rule.onNodeWithTag("overview").performClick()
            assertTrue("a tap does not unfold the overview", waitUntil { bounds("overview").height > folded * 1.5f })
            SystemClock.sleep(600)
            screenshot("overview-unfolded")

            rule.onNodeWithTag("back").performClick()
            rule.onNodeWithTag("back").performClick()
            openSeries()
            // A short one offers nothing.
            assertTrue("the series shows no overview", waitForTag("overview") && shown("A fishing town and its tides."))
            rule.onNodeWithTag("overview").assert(hasNoClickAction())
        }
    }

    @Test
    fun an_episode_downloads_from_its_mark() {
        val held = Held(refused = BELL_TOWER_ID)
        FakeServer(ROUTES + EPISODES_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(held)
            openSeries()
            scrollToMark()
            assertTrue("an episode has no download mark", waitForTag("episode-download"))
            assertEquals("Download", description("episode-download"))
            SystemClock.sleep(600)
            screenshot("mark-arrow")
            rule.onAllNodesWithTag("episode-download").onFirst().performClick()
            assertTrue("the mark queued nothing", waitUntil { held.calls.contains("episode $LOW_WATER_ID") })
            held.set(LOW_WATER_ID, DownloadState.Downloading, SIZE * 42 / 100)
            assertTrue("the mark does not become the ring", waitUntil(10_000) { description("episode-download") == "42%" })
            SystemClock.sleep(600)
            screenshot("mark-ring")
            held.set(LOW_WATER_ID, DownloadState.Done, SIZE)
            assertTrue("the mark does not become the check", waitUntil(10_000) { description("episode-download") == "Downloaded" })
            SystemClock.sleep(600)
            screenshot("mark-check")

            // A refusal says why under its episode.
            rule.onAllNodesWithTag("episode-download")[1].performClick()
            assertTrue("a refusal says nothing", waitFor(NO_ROOM))
            // The episode is one button: its texts are read apart.
            val why = rule.onAllNodes(hasText(NO_ROOM), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
            val episode = rule.onAllNodes(hasText("2. Bell Tower"), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
            assertTrue("the refusal is not under its episode: $why, $episode", why.top >= episode.bottom - 0.5f)
            SystemClock.sleep(600)
            screenshot("mark-refused")
        }
    }

    @Test
    fun the_next_episodes_download_together() {
        val held = Held()
        FakeServer(ROUTES + EPISODES_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(held)
            openSeries()
            rule.onNodeWithTag("download").performClick()
            assertTrue("Download opens no sheet", waitForTag("download-sheet"))
            assertTrue("the sheet does not offer the next 3 episodes", shown("Next 3 episodes"))
            assertTrue("the sheet does not offer each season with its episodes", shown("Season 1") && shown("1 episode") && shown("Season 2") && shown("2 episodes"))
            SystemClock.sleep(800)
            screenshot("download-sheet")
            rule.onNodeWithTag("download-next").performClick()
            assertTrue("the next episodes were not queued together", waitUntil { held.calls.contains("next $TIDEWATER 3") })
            assertTrue("the page does not say what was queued", waitFor("3 episodes queued."))

            rule.onNodeWithTag("download").performClick()
            assertTrue("Download opens no sheet again", waitForTag("download-sheet"))
            rule.onAllNodes(hasText("Season 1") and hasAnyAncestor(hasTestTag("download-sheet"))).onFirst().performClick()
            assertTrue("a season was not queued", waitUntil { held.calls.contains("season $SEASON_1") })
        }
    }

    @Test
    fun a_season_is_chosen_from_the_pill() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openSeries()
            assertTrue("the season is not one pill", waitForTag("season-pill") && rule.onAllNodes(hasText("Season 2") and hasAnyAncestor(hasTestTag("season-pill")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
            assertFalse("the other seasons are on the page", shown("Season 1"))
            val pill = bounds("season-pill")
            val mark = bounds("season-watched")
            assertTrue("Mark all watched is not at the pill's right: $pill, $mark", mark.left >= pill.right && abs(mark.center.y - pill.center.y) < 2f)
            assertTrue("the season says no Mark all watched", shown("Mark all watched"))
            assertTrue("the season's episodes are not shown", waitFor("Bell Tower"))
            SystemClock.sleep(600)
            screenshot("season-pill")
            rule.onNodeWithTag("season-pill").performClick()
            assertTrue("the pill opens no list of seasons", waitForTag("seasons-sheet") && shown("Season 1"))
            SystemClock.sleep(800)
            screenshot("seasons")
            rule.onAllNodes(hasText("Season 1") and hasAnyAncestor(hasTestTag("seasons-sheet"))).onFirst().performClick()
            assertTrue("the season chosen does not replace the episodes", waitUntil { shown("First Light") && !shown("Bell Tower") })
            assertTrue("the pill does not say the season chosen", rule.onAllNodes(hasText("Season 1") and hasAnyAncestor(hasTestTag("season-pill")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
            SystemClock.sleep(600)
            screenshot("season-chosen")
        }
    }

    @Test
    fun the_long_presses_play_from_the_start() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val served = File(instrumentation.targetContext.cacheDir, "harbour.mkv")
        instrumentation.context.assets.open("film-4x3-h264.mkv").use { from -> served.outputStream().use { from.copyTo(it) } }
        val files = mapOf("/Videos/$HARBOUR/stream" to served, "/Videos/$LOW_WATER_ID/stream" to served)
        FakeServer(ROUTES + LOW_WATER_PLAYS, files = files, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            // A film in progress, from its poster.
            rule.onAllNodes(hasText("The Quiet Harbour", substring = true)).onFirst().performTouchInput { longClick() }
            assertTrue("a long press on a film in progress opened no sheet", waitForTag("actions"))
            assertTrue("the film's sheet does not offer Resume", shown("Resume"))
            assertTrue("the film's sheet does not offer Play from the start", waitForTag("action-start-over") && shown("Play from the start"))
            SystemClock.sleep(800)
            screenshot("film-long-press")
            rule.onNodeWithTag("action-start-over").performClick()
            assertTrue("Play from the start did not play the film", waitUntil(30_000) { begun(server, HARBOUR) != null })
            assertFalse("Play from the start asked where to start", shown("From the start"))
            assertTrue("the film did not play from the start", fromTheStart(begun(server, HARBOUR)!!))
            pressBack()

            // An episode in progress, from its line.
            narrow(Held())
            openSeries()
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasText("1. Low Water", substring = true)) }
            rule.onAllNodes(hasText("1. Low Water", substring = true)).onFirst().performTouchInput { longClick() }
            assertTrue("a long press on an episode in progress opened no sheet", waitForTag("actions"))
            assertTrue("the episode's sheet does not offer Play from the start", waitForTag("action-start-over") && shown("Play from the start"))
            SystemClock.sleep(800)
            screenshot("episode-long-press")
            rule.onNodeWithTag("action-start-over").performClick()
            assertTrue("Play from the start did not play the episode", waitUntil(30_000) { begun(server, LOW_WATER_ID) != null })
            assertTrue("the episode did not play from the start", fromTheStart(begun(server, LOW_WATER_ID)!!))
            pressBack()

            // An episode not started offers no Play from the start.
            narrow(Held())
            openSeries()
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasText("2. Bell Tower", substring = true)) }
            rule.onAllNodes(hasText("2. Bell Tower", substring = true)).onFirst().performTouchInput { longClick() }
            assertTrue("a long press on an episode opened no sheet", waitForTag("actions"))
            assertFalse("an episode not started offers Play from the start", tagged("action-start-over"))
        }
    }

    /** The first report that [item] plays, once the server got it. */
    private fun begun(server: FakeServer, item: String): Pair<String, String>? =
        server.reports.toList().firstOrNull { it.first == "/Sessions/Playing" && it.second.contains(item) }

    @Test
    fun an_episodes_download_shows_its_mark_at_once_from_the_long_press() {
        val held = Held()
        FakeServer(ROUTES + EPISODES_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(held)
            openSeries()
            scrollToMark()
            assertTrue("an episode has no download mark", waitForTag("episode-download"))
            // Just after the marks read their downloads: the next reading is seconds away.
            val asked = held.asked.get()
            assertTrue("the marks never read their downloads", waitUntil { held.asked.get() > asked })
            rule.onAllNodes(hasText("1. Low Water", substring = true)).onFirst().performTouchInput { longClick() }
            assertTrue("a long press on an episode opened no sheet", waitForTag("action-download"))
            rule.onNodeWithTag("action-download").performClick()
            assertTrue("Download queued nothing", waitUntil { held.calls.contains("episode $LOW_WATER_ID") })
            assertTrue(
                "the mark did not show the download at once",
                waitUntil(1_500) { description("episode-download") == "Queued" },
            )
            SystemClock.sleep(600)
            screenshot("long-press-queued")
        }
    }

    @Test
    fun every_target_is_a_thumb_wide() {
        FakeServer(FOUR_ACTIONS + EPISODES_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            val width = px(NARROW)
            listOf("play", "my-list", "watched", "start-over", "trailer", "download").forEach { thumbWide(it, width) }
            runCatching { rule.onNodeWithTag("tracks").performScrollTo() }
            thumbWide("tracks", width)
            rule.onNodeWithTag("back").performClick()
            rule.onNodeWithTag("back").performClick()
            openSeries()
            listOf("play", "my-list", "download").forEach { thumbWide(it, width) }
            scrollToMark()
            assertTrue("an episode has no download mark", waitForTag("episode-download"))
            listOf("season-pill", "season-watched", "episode-download").forEach { thumbWide(it, width) }

            // With the largest font, the series' top and its season's line are whole.
            narrow(Held(), LARGEST_FONT)
            openSeries()
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("season-watched")) }
            assertTrue("the season has no Mark all watched", waitForTag("season-watched"))
            listOf("season-pill", "season-watched").forEach { thumbWide(it, width) }
            SystemClock.sleep(800)
            screenshot("series-largest-font")
        }
    }

    /** The page's name in text, in its picture: what TalkBack reads, as a heading. */
    private fun name(title: String) =
        rule.onAllNodes(hasText(title) and hasAnyAncestor(hasTestTag("title-header")), useUnmergedTree = true).fetchSemanticsNodes()

    /** The logo lies within the page's margins and 88 dp high at most, aligned with the facts under it. */
    private fun fitted() {
        val logo = bounds("title-logo")
        val facts = bounds("facts")
        assertTrue("the logo is wider than the page: $logo", logo.left >= px(16) - 0.5f && logo.right <= px(NARROW) - px(16) + 0.5f)
        assertTrue("the logo is higher than 88 dp: $logo", logo.height <= px(88) + 0.5f && logo.height > 1f)
        assertTrue("the logo is not aligned with the facts: $logo, $facts", abs(logo.left - facts.left) < 1f && logo.bottom <= facts.top + 0.5f)
    }

    @Test
    fun a_film_with_a_logo_shows_it_in_place_of_its_name_nothing_moving_and_talkback_reads_the_name() {
        // The logo is held until the page is measured without it.
        val gate = CountDownLatch(1)
        val routes = ROUTES + mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replaceFirst("\"ImageTags\":{\"Primary\":\"p-$HARBOUR\"}", "\"ImageTags\":{\"Primary\":\"p-$HARBOUR\",\"Logo\":\"l-$HARBOUR\"}"),
            "/Items/$HARBOUR/Images/Logo" to { gate.await(15, TimeUnit.SECONDS); logo() },
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openFilm()
            assertTrue("the logo was never asked", waitUntil { server.requests.toList().any { it.contains("/Items/$HARBOUR/Images/Logo") } })
            assertTrue("the name is not in text until the logo comes", waitForTag("facts") && name("The Quiet Harbour").isNotEmpty())
            assertFalse("a logo shows before it came", tagged("title-logo"))
            SystemClock.sleep(600)
            val facts = bounds("facts")
            val play = bounds("play")
            screenshot("film-logo-coming")

            gate.countDown()
            assertTrue("the film's logo never took the place of its name", waitUntil { tagged("title-logo") })
            SystemClock.sleep(600)
            screenshot("film-logo-360")
            fitted()
            assertEquals("the facts moved when the logo came", facts.top, bounds("facts").top, 0.5f)
            assertEquals("Play moved when the logo came", play.top, bounds("play").top, 0.5f)
            val named = name("The Quiet Harbour")
            assertTrue("TalkBack reads no name on a page with a logo", named.isNotEmpty())
            assertTrue("TalkBack does not read the name as a heading", named.first().config.contains(SemanticsProperties.Heading))

            narrow(Held(), LARGEST_FONT)
            openFilm()
            assertTrue("the logo does not show with the largest font", waitUntil { tagged("title-logo") })
            SystemClock.sleep(800)
            screenshot("film-logo-largest-font")
            fitted()
        }
    }

    @Test
    fun a_series_with_a_logo_shows_it_and_a_title_without_one_or_whose_logo_fails_shows_its_name() {
        val withLogo = AtomicBoolean(true)
        // A tag of its own: the phone keeps the logo another test loaded, and would not ask for it again.
        val harbour = HARBOUR_DETAIL.replaceFirst("\"ImageTags\":{\"Primary\":\"p-$HARBOUR\"}", "\"ImageTags\":{\"Primary\":\"p-$HARBOUR\",\"Logo\":\"broken-$HARBOUR\"}")
        val routes = ROUTES + mapOf(
            "/Items/$TIDEWATER" to TIDEWATER_DETAIL.replaceFirst("\"ImageTags\":{\"Primary\":\"p-$TIDEWATER\"}", "\"ImageTags\":{\"Primary\":\"p-$TIDEWATER\",\"Logo\":\"l-$TIDEWATER\"}"),
            "/Items/$TIDEWATER/Images/Logo" to logo(),
            // The film names a logo the server then fails to give, until it names none.
            "/Items/$HARBOUR" to { if (withLogo.get()) harbour else HARBOUR_DETAIL },
            "/Items/$HARBOUR/Images/Logo" to Status(500),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            narrow(Held())
            openSeries()
            assertTrue("the series' logo never took the place of its name", waitUntil { tagged("title-logo") })
            SystemClock.sleep(800)
            screenshot("series-logo-360")
            fitted()
            assertTrue("TalkBack does not read the series' name as a heading", name("Tidewater").firstOrNull()?.config?.contains(SemanticsProperties.Heading) == true)

            narrow(Held(), LARGEST_FONT)
            openSeries()
            assertTrue("the series' logo does not show with the largest font", waitUntil { tagged("title-logo") })
            SystemClock.sleep(800)
            screenshot("series-logo-largest-font")
            fitted()

            // A logo that fails to load: the name in text.
            narrow(Held())
            openFilm()
            assertTrue("the failing logo was never asked", waitUntil { server.requests.toList().any { it.contains("/Items/$HARBOUR/Images/Logo") } })
            SystemClock.sleep(1_500)
            assertFalse("a logo that failed shows", tagged("title-logo"))
            assertTrue("a logo that failed leaves no name", name("The Quiet Harbour").isNotEmpty())
            screenshot("film-logo-failed")

            // A title without a logo: its name in text, as before.
            withLogo.set(false)
            rule.onNodeWithTag("back").performClick()
            rule.onAllNodes(hasText("The Quiet Harbour") and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
            assertTrue("the film's page never showed again", waitForTag("film") && waitForTag("facts"))
            SystemClock.sleep(800)
            assertFalse("a title without a logo shows one", tagged("title-logo"))
            assertTrue("a title without a logo shows no name", name("The Quiet Harbour").isNotEmpty())
            screenshot("film-no-logo")
        }
    }

    /**
     * Downloads held in memory: each call is written down; [refused] is refused for lack of room.
     * A test moves a download along with [set].
     */
    class Held(private val refused: String? = null) : Downloads {
        val calls: MutableList<String> = CopyOnWriteArrayList()
        private val rows: MutableList<DownloadRow> = CopyOnWriteArrayList()

        private fun row(id: String, state: DownloadState, received: Long, version: String?) = DownloadRow(
            id = id, title = "Invented", caption = null, series = null, seriesTitle = null, season = null, episode = null,
            state = state, received = received, size = SIZE, poster = null, watched = false, gone = false, update = false,
            version = version, playable = state == DownloadState.Done,
        )

        fun set(id: String, state: DownloadState, received: Long, version: String? = null) {
            // Replaced in place: a page reading between a removal and an add would see the download gone.
            val new = row(id, state, received, version)
            synchronized(rows) {
                val at = rows.indexOfFirst { it.id == id }
                if (at >= 0) rows[at] = new else rows += new
            }
        }

        override fun page() = DownloadsPage(rows.toList(), 0, 41_800_000_000)

        /** How many times a download was read. */
        val asked = AtomicInteger()

        override fun status(id: String) = rows.toList().firstOrNull { it.id == id }.also { asked.incrementAndGet() }

        override fun downloadFilm(id: String, version: String?) {
            calls += "film $id $version"
            set(id, DownloadState.Queued, 0)
        }

        override fun downloadEpisode(id: String, version: String?) {
            calls += "episode $id"
            if (id == refused) throw CoreException(NO_ROOM)
            set(id, DownloadState.Queued, 0)
        }

        override fun downloadSeason(series: String, season: String) = 1.also { calls += "season $season" }

        override fun downloadNext(series: String, count: Int) = count.also { calls += "next $series $count" }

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

        /** Written down, then refused: no file plays in these tests. */
        override fun play(id: String, offline: Boolean): ServerPlayback {
            calls += "play $id"
            throw CoreException("no play in these tests")
        }

        override fun title(id: String): DownloadedTitle? = null
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val SIZE = 1_400_000_000L
        const val SOURCE_1080 = "5a000000000000000000000000000002"
        const val LOW_WATER_ID = "e0000000000000000000000000000021"
        const val BELL_TOWER_ID = "e0000000000000000000000000000022"
        const val NO_ROOM = "Not enough space: 2.1 GB more are needed."
        const val YOUTUBE = "https://www.youtube.com/watch?v=inventedTid"

        val LONG_OVERVIEW = "A lighthouse keeper finds a boat with no crew, its log written up to the next morning. " +
            "The harbour master says the boat sank thirty years ago; the keeper's daughter says she saw it leave last night. " +
            "As the fog comes in for a week, the village argues over who should read the last page, and who should burn it. " +
            "Nobody agrees on the tide tables any more, and the bell in the old church rings at hours nobody set."

        /** The film downloadable, with a trailer: four actions. */
        val FILM_DOWNLOADABLE: Map<String, Any> = mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replaceFirst("\"Type\":\"Movie\"", "\"Type\":\"Movie\",\"CanDownload\":true"),
            "/Items/$HARBOUR/PlaybackInfo" to """{"MediaSources":[{"Id":"$SOURCE_1080","Name":"The Quiet Harbour - 1080p","Container":"mkv","MediaStreams":[]}],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
        )

        val FOUR_ACTIONS: Map<String, Any> = ROUTES + mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replaceFirst("\"Type\":\"Movie\"", "\"Type\":\"Movie\",\"CanDownload\":true,\"RemoteTrailers\":[{\"Url\":\"$YOUTUBE\"}]"),
            "/Items/$TIDEWATER" to TIDEWATER_DETAIL.replaceFirst("\"People\":[]", "\"People\":[],\"RemoteTrailers\":[{\"Url\":\"$YOUTUBE\"}]"),
        )

        /** Low Water, in progress, plays: its one version. */
        val LOW_WATER_PLAYS: Map<String, Any> = run {
            val source = """{"Id":"5a000000000000000000000000000021","Name":"Low Water - 480p","Container":"mkv","MediaStreams":[]}"""
            mapOf(
                "/Items/$LOW_WATER_ID" to LOW_WATER.removeSuffix("}") + ""","MediaSources":[$source]}""",
                "/Items/$LOW_WATER_ID/PlaybackInfo" to """{"MediaSources":[$source],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
            )
        }

        private fun downloadable(episode: String) = episode.replaceFirst("\"Type\":\"Episode\"", "\"Type\":\"Episode\",\"CanDownload\":true")

        /** Each episode downloadable; the seasons say how many episodes they hold. */
        val EPISODES_DOWNLOADABLE: Map<String, Any> = mapOf(
            "/Shows/$TIDEWATER/Seasons" to items(
                """{"Id":"$SEASON_1","Name":"Season 1","Type":"Season","IndexNumber":1,"ChildCount":1}""",
                """{"Id":"$SEASON_2","Name":"Season 2","Type":"Season","IndexNumber":2,"ChildCount":2}""",
            ),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_1" to items(downloadable(FIRST_LIGHT)),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(downloadable(LOW_WATER), downloadable(BELL_TOWER)),
        )

        /** One version, one audio track and twelve subtitles: the sheet scrolls. */
        val MANY_TRACKS = film(
            HARBOUR, "The Quiet Harbour", 1998,
            ""","CommunityRating":7.4,"OfficialRating":"PG-13","Overview":"A lighthouse keeper finds a boat with no crew.","Genres":["Drama"],""" +
                """"MediaSources":[{"Id":"$SOURCE_1080","Name":"The Quiet Harbour - 1080p","Container":"mkv","MediaStreams":[""" +
                """{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080},""" +
                """{"Type":"Audio","Index":1,"Codec":"aac","Language":"eng","Channels":6}""" +
                listOf("eng", "eng", "fre", "ger", "spa", "ita", "por", "dut", "jpn", "kor", "chi", "rus").mapIndexed { at, language ->
                    """,{"Type":"Subtitle","Index":${at + 2},"Codec":"subrip","Language":"$language"}"""
                }.joinToString("") +
                "]}]",
        )
    }
}
