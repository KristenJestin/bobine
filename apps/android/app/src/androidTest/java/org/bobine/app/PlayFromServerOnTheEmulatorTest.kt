package org.bobine.app

import androidx.activity.compose.setContent
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.bobine.core.RustCore
import org.bobine.core.RustPlayer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A film of a fake Jellyfin server played by the real app, the real Rust core and the real libmpv:
 * it was started elsewhere, so the player offers to resume it; it streams with the token in a
 * header, never in an address; the intro can be skipped; the server is told it plays, where the
 * viewer is, and that it ended at its end, which marks it watched. The token reaches no log.
 *
 * The film is `film-4x3-h264.mkv` of `emulator.sh` (20 seconds, a yellow SRT shown from the
 * start), served as the server's file.
 */
class PlayFromServerOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [condition], then fails saying [what] if it never came. */
    private fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        if (!condition()) screenshot("timeout")
        assertTrue(what, condition())
    }

    private fun ticks(report: Pair<String, String>?): Long =
        Regex("\"PositionTicks\":\\s*(\\d+)").find(report?.second.orEmpty())?.groupValues?.get(1)?.toLong() ?: -1

    @Test
    fun a_film_of_the_server_resumes_plays_and_is_reported_to_its_end() {
        val film = File(instrumentation.targetContext.cacheDir, "served.mkv")
        instrumentation.context.assets.open(FILM_4X3).use { from -> film.outputStream().use { from.copyTo(it) } }
        FakeServer(ROUTES, files = mapOf("/Videos/$FILM/stream" to film), token = TOKEN).use { server ->
            val core = rule.activity.core as RustCore
            core.signIn(server.address, USER, PASSWORD)
            rule.runOnUiThread {
                rule.activity.setContent { BobineTheme { PlayFromServer(RustPlayer(core), PlayRequest(FILM), onClose = {}) } }
            }

            waitFor("no Resume at 0:00:05", 20_000) { shown("Resume at 0:00:05") }
            assertTrue(shown("From the start"))
            screenshot("resume")
            rule.onNodeWithText("Resume at 0:00:05").performClick()

            waitForSubtitle(SubtitleInk.Yellow, "playing")
            waitFor("the server was not told it plays", 20_000) { server.reports.any { it.first == "/Sessions/Playing" } }
            val started = server.reports.first { it.first == "/Sessions/Playing" }
            // The body holds invented ids and positions only: what the server got, if it is wrong.
            assertTrue("it did not start at the resume point: ${started.second}", ticks(started) >= 40_000_000)
            assertTrue("the film was not streamed", server.streamed.isNotEmpty())
            assertTrue("a request for the film came without the token in its header", server.streamed.all { it })
            assertFalse(
                "the token rides in an address",
                server.requests.any { it.contains(TOKEN) || it.contains("ApiKey", ignoreCase = true) },
            )

            // The intro is from 0:06 to 0:12.
            waitFor("no Skip intro", 20_000) { shown("Skip intro") }
            screenshot("skip-intro")
            rule.onNodeWithText("Skip intro").performClick()
            waitFor("the server was not told of the seek", 20_000) { server.reports.any { it.first == "/Sessions/Playing/Progress" } }

            waitFor("the server was not told it stopped", 60_000) { server.reports.any { it.first == "/Sessions/Playing/Stopped" } }
            screenshot("ended")
            val stopped = server.reports.first { it.first == "/Sessions/Playing/Stopped" }
            // Past 90 % of its 20 seconds: the server marks it watched.
            assertTrue("it did not stop at its end: ${ticks(stopped)}", ticks(stopped) >= 180_000_000)

            val logged = Runtime.getRuntime().exec(arrayOf("logcat", "-d")).inputStream.bufferedReader().readText()
            assertFalse("the token reached the log", logged.contains(TOKEN))
            assertFalse("a stream address with a token reached the log", logged.contains("ApiKey=", ignoreCase = true))
        }
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILM = "f0000000000000000000000000000001"
        const val SOURCE = "5a000000000000000000000000000001"

        /** The film's one version: the streams of `film-4x3-h264.mkv`. */
        const val VERSION = """{"Id":"$SOURCE","Name":"Invented 480p","Container":"mkv","MediaStreams":[
            {"Type":"Video","Index":0,"Codec":"h264","Width":640,"Height":480},
            {"Type":"Audio","Index":1,"Codec":"aac","Language":"eng"},
            {"Type":"Subtitle","Index":2,"Codec":"subrip","Language":"eng","Title":"Plain","IsDefault":true},
            {"Type":"Subtitle","Index":3,"Codec":"ass","Language":"fre","Title":"Styled"}]}"""

        /** What Jellyfin answers, invented: the film was stopped at 0:05 on another device. */
        val ROUTES = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/Items/$FILM" to """{"Id":"$FILM","Name":"The Invented Harbour","Type":"Movie","RunTimeTicks":200000000,
                "UserData":{"PlaybackPositionTicks":50000000,"PlayCount":0,"Played":false},"MediaSources":[$VERSION]}""",
            "/Items/$FILM/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$FILM/PlaybackInfo" to """{"MediaSources":[$VERSION],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
            "/MediaSegments/$FILM" to """{"Items":[{"Type":"Intro","StartTicks":60000000,"EndTicks":120000000}],"TotalRecordCount":1}""",
            "/Sessions/Playing" to "",
            "/Sessions/Playing/Progress" to "",
            "/Sessions/Playing/Stopped" to "",
        )
    }
}
