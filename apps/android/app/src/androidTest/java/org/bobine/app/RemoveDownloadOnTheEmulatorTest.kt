package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import java.util.Collections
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
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A download removed from the title's page (#298), on a phone 360 dp wide: the sheet a press on
 * Downloaded opens for a film downloaded and for one under way, and a series' Download sheet
 * removing a season after its confirmation. The pages are the real app's over downloads held in
 * memory (invented titles).
 */
class RemoveDownloadOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    /** The button `download` saying [label]. */
    private fun says(label: String) = waitUntil {
        rule.onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag("download")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    /** What each episode's download mark says, in the order of the page. */
    private fun marks() = rule.onAllNodesWithTag("episode-download").fetchSemanticsNodes().map {
        it.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
    }

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** The app again, [NARROW] wide, over [downloads]. */
    private fun narrow(downloads: Downloads) {
        val start = Any()
        rule.runOnUiThread {
            rule.activity.setContent {
                key(start) {
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) { App(rule.activity.core, downloads) }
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
        assertTrue("the film's page never showed", waitForTag("film") && waitForTag("download"))
    }

    private fun openSeries() {
        tap("Series")
        assertTrue("the series' grid never showed", waitUntil { rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().isNotEmpty() })
        rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
        assertTrue("the series' page never showed", waitForTag("series") && waitForTag("download"))
    }

    @Test
    fun a_downloaded_film_is_removed_from_its_page() {
        val kept = Kept().apply { set(film(HARBOUR, DownloadState.Done, SIZE)) }
        FakeServer(ROUTES + FILM_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(kept)
            openFilm()
            assertTrue("the film does not say Downloaded", says("Downloaded"))
            rule.onNodeWithTag("download").performClick()
            assertTrue("Downloaded opens no sheet", waitForTag("download-choices"))
            assertTrue("the sheet does not say the version and its size", shown("1080p") && shown("1.4 GB"))
            assertTrue("the sheet offers no removal", shown("Remove from this phone"))
            SystemClock.sleep(800)
            screenshot("downloaded-sheet")
            rule.onNodeWithTag("download-remove").performClick()
            assertTrue("the film was not removed", waitUntil { kept.calls.contains("remove $HARBOUR") })
            assertTrue("the button does not say Download again", says("Download"))
            SystemClock.sleep(600)
            screenshot("removed")
        }
    }

    @Test
    fun a_download_under_way_is_stopped_from_its_page() {
        val kept = Kept().apply { set(film(HARBOUR, DownloadState.Downloading, 588_000_000)) }
        FakeServer(ROUTES + FILM_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(kept)
            openFilm()
            assertTrue("the film does not say its progress", says("42%"))
            rule.onNodeWithTag("download").performClick()
            assertTrue("a download under way opens no sheet", waitForTag("download-choices"))
            assertTrue("the sheet offers no cancel", shown("Cancel the download"))
            SystemClock.sleep(800)
            screenshot("under-way-sheet")
            rule.onNodeWithTag("download-cancel").performClick()
            assertTrue("the download was not stopped", waitUntil { kept.calls.contains("remove $HARBOUR") })
            assertTrue("the button does not say Download again", says("Download"))
        }
    }

    @Test
    fun a_series_removes_a_seasons_downloads_after_a_confirmation() {
        val kept = Kept().apply {
            set(episode(LOW_WATER_ID, "Low Water", 1))
            set(episode(BELL_TOWER_ID, "Bell Tower", 2))
        }
        FakeServer(ROUTES + EPISODES_DOWNLOADABLE, token = TOKEN).use { server ->
            signIn(server)
            narrow(kept)
            openSeries()
            rule.onNodeWithTag("download").performClick()
            assertTrue("Download opens no sheet", waitForTag("download-sheet"))
            assertTrue("the sheet does not say what is on the phone", waitFor("On this phone") && shown("Remove Season 2") && shown("2 episodes · 2.8 GB"))
            SystemClock.sleep(800)
            screenshot("series-sheet")
            rule.onNodeWithTag("remove-season").performClick()
            assertTrue("the removal asks nothing", waitForTag("remove-season-confirm") && shown("Remove 2 episodes of Season 2?") && shown("They take 2.8 GB."))
            assertTrue("removed before the confirmation", kept.calls.none { it.startsWith("remove") })
            // Every question of the app looks the same (#309): its title 18 sp, its text 14 sp, Remove red.
            val title = style(hasText("Remove 2 episodes of Season 2?", substring = true))
            assertEquals("the question's title is not 18 sp", 18f, title.fontSize.value, 0.01f)
            assertEquals("the question's text is not 14 sp", 14f, style(hasText("Their files are deleted", substring = true)).fontSize.value, 0.01f)
            assertEquals("Remove is not red", Danger, style(hasText("Remove") and hasAnyAncestor(hasTestTag("remove-season-confirm"))).color)
            SystemClock.sleep(600)
            screenshot("season-confirm")
            rule.onNodeWithTag("remove-season-confirm").performClick()
            assertTrue("the season was not removed", waitUntil { kept.calls.containsAll(listOf("remove $LOW_WATER_ID", "remove $BELL_TOWER_ID")) })
            assertTrue("the page does not say what was removed", waitFor("2 episodes removed."))
            // The marks read their downloads at once, not at their next turn 5 s later.
            assertTrue("the episodes still wear the check after the season was removed", waitUntil(2_500) { marks() == listOf("Download", "Download") })
            SystemClock.sleep(600)
            screenshot("season-removed")
        }
    }

    /** How the words [words] are drawn, as the screen lays them out. */
    private fun style(words: SemanticsMatcher): TextStyle {
        val laid = mutableListOf<TextLayoutResult>()
        rule.onAllNodes(words, useUnmergedTree = true).onFirst().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laid) }
        return laid.first().layoutInput.style
    }

    /** Downloads held in memory, each removal written down. */
    class Kept : Downloads {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val rows: MutableList<DownloadRow> = Collections.synchronizedList(mutableListOf())

        fun set(row: DownloadRow) {
            synchronized(rows) {
                rows.removeAll { it.id == row.id }
                rows += row
            }
        }

        override fun page() = DownloadsPage(rows.toList(), rows.toList().sumOf { it.received }, 41_800_000_000)

        override fun status(id: String) = rows.toList().firstOrNull { it.id == id }

        override fun downloadFilm(id: String, version: String?) {
            calls += "film $id"
            set(film(id, DownloadState.Queued, 0))
        }

        override fun downloadEpisode(id: String, version: String?) {
            calls += "episode $id"
        }

        override fun downloadSeason(series: String, season: String) = 0

        override fun downloadNext(series: String, count: Int) = 0

        override fun run(stop: Stop) = RunEnd.FINISHED

        override fun pause(id: String) = Unit

        override fun resume(id: String) = Unit

        override fun startUpdate(id: String) = Unit

        override fun remove(id: String) {
            calls += "remove $id"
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
        const val SIZE = 1_400_000_000L
        const val SOURCE_1080 = "5a000000000000000000000000000002"
        const val LOW_WATER_ID = "e0000000000000000000000000000021"
        const val BELL_TOWER_ID = "e0000000000000000000000000000022"

        fun film(id: String, state: DownloadState, received: Long) = DownloadRow(
            id = id, title = "The Quiet Harbour", caption = "1998", series = null, seriesTitle = null, season = null, episode = null,
            state = state, received = received, size = SIZE, poster = null, watched = false, gone = false, update = false,
            version = SOURCE_1080, versionName = "1080p", playable = state == DownloadState.Done,
        )

        fun episode(id: String, title: String, number: Int) = DownloadRow(
            id = id, title = title, caption = "S2 · E$number", series = TIDEWATER, seriesTitle = "Tidewater", season = 2, episode = number,
            state = DownloadState.Done, received = SIZE, size = SIZE, poster = null, watched = false, gone = false, update = false,
            version = SOURCE_1080, versionName = "1080p", playable = true,
        )

        val FILM_DOWNLOADABLE: Map<String, Any> = mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replaceFirst("\"Type\":\"Movie\"", "\"Type\":\"Movie\",\"CanDownload\":true"),
            "/Items/$HARBOUR/PlaybackInfo" to """{"MediaSources":[{"Id":"$SOURCE_1080","Name":"The Quiet Harbour - 1080p","Container":"mkv","MediaStreams":[]}],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
        )

        private fun downloadable(episode: String) = episode.replaceFirst("\"Type\":\"Episode\"", "\"Type\":\"Episode\",\"CanDownload\":true")

        val EPISODES_DOWNLOADABLE: Map<String, Any> = mapOf(
            "/Shows/$TIDEWATER/Seasons" to items(
                """{"Id":"$SEASON_1","Name":"Season 1","Type":"Season","IndexNumber":1,"ChildCount":1}""",
                """{"Id":"$SEASON_2","Name":"Season 2","Type":"Season","IndexNumber":2,"ChildCount":2}""",
            ),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_1" to items(downloadable(FIRST_LIGHT)),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(downloadable(LOW_WATER), downloadable(BELL_TOWER)),
        )
    }
}
