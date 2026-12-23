package org.bobine.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import java.io.File
import kotlin.concurrent.thread
import org.bobine.core.DownloadState
import org.bobine.core.Stop
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A season's first two episodes downloaded for a train, then no server: the first one, played from
 * the Downloads page to its end, offers the second, which plays from its file; with "Play the next
 * episode by itself" on (the Settings, #241), the second plays with no tap.
 *
 * Both episodes are `film-4x3-h264.mkv` of `emulator.sh` (20 seconds, a yellow SRT shown from the
 * start), served as the server's files.
 */
class OfflineNextEpisodeOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun shown(tag: String, text: String? = null): Boolean {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
        return rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    /** No download left and no download worker running for the next test. */
    @After
    fun removeTheDownloads() {
        WorkManager.getInstance(context).cancelUniqueWork(Downloading.WORK).result.get()
        thread { EPISODES.forEach { runCatching { Phone.downloads(context).remove(it) } } }.join()
    }

    @Test
    fun the_next_downloaded_episode_is_offered_offline() {
        // The next episode waits for a tap when the setting is off.
        SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE)).playNext = false
        playTheFirstEpisodeOffline()
        waitFor("the end of the first episode offers no next one", 60_000) { shown("offer", "Next: S1 · E2 · Bell Tower") }
        screenshot("offer")
        rule.onNodeWithTag("offer").performClick()
        theSecondEpisodePlays()
    }

    @Test
    fun the_next_downloaded_episode_plays_by_itself_offline() {
        playTheFirstEpisodeOffline()
        // Twenty seconds to its end, ten counted down, then the second with no tap: its line shows in
        // the controls.
        waitFor("the end of the first episode counts no next one down", 60_000) { shown("offer", "Next: S1 · E2 · Bell Tower in ") }
        screenshot("countdown")
        waitFor("the second episode did not play by itself", 90_000) {
            if (!controlsShown()) runCatching { showControls() }
            rule.onAllNodes(hasText("S1 · E2 · Bell Tower", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        theSecondEpisodePlays()
    }

    /** Both episodes downloaded from a server now gone, as in airplane mode; the first plays from the Downloads page. */
    private fun playTheFirstEpisodeOffline() {
        val file = File(context.cacheDir, "episode.mkv")
        instrumentation.context.assets.open(FILM_4X3).use { from -> file.outputStream().use { from.copyTo(it) } }
        val files = mapOf("/Items/$SOURCE_1/Download" to file, "/Items/$SOURCE_2/Download" to file)
        FakeServer(routes(file.length()), files = files, token = TOKEN).use { server ->
            waitFor("no sign-in", 30_000) { shown("address") }
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            waitFor("no home", 30_000) { shown("home") }
            val downloads = Phone.downloads(context)
            thread { EPISODES.forEach { downloads.downloadEpisode(it, null) } }.join()
            val until = SystemClock.uptimeMillis() + 60_000
            while (EPISODES.any { downloads.status(it)?.state != DownloadState.Done }) {
                assertTrue("the episodes did not download", SystemClock.uptimeMillis() < until)
                downloads.run(Stop())
                SystemClock.sleep(200)
            }
        }

        rule.onNodeWithTag("menu").performClick()
        rule.onNodeWithTag("downloads-page").performClick()
        waitFor("the first episode is not on the Downloads page", 30_000) { shown("play:$FIRST") }
        rule.onNodeWithTag("play:$FIRST").performClick()
        waitForSubtitle(SubtitleInk.Yellow, "first")
    }

    private fun theSecondEpisodePlays() {
        // Played a moment by the other test of this class, the second may offer to resume: it
        // starts from the start, as on a phone just installed.
        val fromTheStart = hasTestTag("start-choice") and hasText("From the start")
        runCatching { rule.waitUntil(5_000) { rule.onAllNodes(fromTheStart).fetchSemanticsNodes().isNotEmpty() } }
        if (rule.onAllNodes(fromTheStart).fetchSemanticsNodes().isNotEmpty()) rule.onAllNodes(fromTheStart)[0].performClick()
        waitForSubtitle(SubtitleInk.Yellow, "second")
        showControls()
        waitFor("the second episode does not play", 10_000) {
            rule.onAllNodes(hasText("S1 · E2 · Bell Tower", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        screenshot("second")
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val SERIES = "50000000000000000000000000000001"
        const val SEASON = "5e000000000000000000000000000001"
        const val FIRST = "e0000000000000000000000000000011"
        const val SECOND = "e0000000000000000000000000000012"
        const val SOURCE_1 = "5a000000000000000000000000000011"
        const val SOURCE_2 = "5a000000000000000000000000000012"
        val EPISODES = listOf(FIRST, SECOND)

        /** An episode of the invented series, its one version the 20 seconds of [size] bytes. */
        fun episode(id: String, source: String, number: Int, name: String, size: Long) =
            """{"Id":"$id","Name":"$name","Type":"Episode","SeriesName":"Invented Tides","SeriesId":"$SERIES",
                "SeasonId":"$SEASON","ParentIndexNumber":1,"IndexNumber":$number,"RunTimeTicks":200000000,"CanDownload":true,
                "UserData":{"PlaybackPositionTicks":0,"PlayCount":0,"Played":false},
                "MediaSources":[{"Id":"$source","Name":"Invented 480p","Container":"mkv","Size":$size,"ETag":"invented-$number","MediaStreams":[
                    {"Type":"Video","Index":0,"Codec":"h264","Width":640,"Height":480},
                    {"Type":"Audio","Index":1,"Codec":"aac","Language":"eng"},
                    {"Type":"Subtitle","Index":2,"Codec":"subrip","Language":"eng","Title":"Plain","IsDefault":true}]}]}"""

        /** What Jellyfin answers, invented: a series whose first season's two episodes can be downloaded. */
        fun routes(size: Long): Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[],"TotalRecordCount":0}""",
            "/Sessions/Logout" to "",
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[]",
            "/Items/$SERIES" to """{"Id":"$SERIES","Name":"Invented Tides","Type":"Series","ProductionYear":2024}""",
            "/Items/$SERIES/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$FIRST" to episode(FIRST, SOURCE_1, 1, "Low Water", size),
            "/Items/$SECOND" to episode(SECOND, SOURCE_2, 2, "Bell Tower", size),
        )
    }
}
