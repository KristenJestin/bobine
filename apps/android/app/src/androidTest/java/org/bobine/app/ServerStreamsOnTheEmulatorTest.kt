package org.bobine.app

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.bobine.core.RustCore
import org.bobine.core.RustPlayer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What mpv reads of the server beyond a direct play over http (#221): the server's conversion (an
 * HLS playlist and its segments) with a subtitle file beside it, behind a proxy that redirects
 * within the server's host, and a redirect to another host, which the token never follows.
 *
 * The conversion is `converted.m3u8` of `emulator.sh` (the 4:3 film, 20 seconds, in segments of
 * 4), its subtitle `plain.srt` (yellow); the direct play's file is broken, so the server is asked
 * to convert it, as a phone that cannot read a file does.
 */
class ServerStreamsOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun a_converted_film_leaves_nothing_in_the_log() {
        play(ROUTES, conversion()) { server ->
            converted(server, "/videos/$FILM/master.m3u8")
            waitForSubtitle(SubtitleInk.Yellow, "converted-playing")
            showControls()
            assertTrue("the line does not say the server converts it", shown("converted by the server"))
            screenshot("converted-controls")
            assertTrue("the playlist was not read", server.requests.toList().any { it.contains("/master.m3u8") })
            assertTrue("no segment was read", server.requests.toList().any { it.contains("/converted-") })
            assertTrue("the subtitle file was not read", server.requests.toList().any { it.contains("/Subtitles/4/") })
            assertTrue("a request of the conversion came without the token in its header", server.streamed.toList().all { it })
            assertFalse(
                "the token rides in an address",
                server.requests.toList().any { it.contains(TOKEN) || it.contains("ApiKey", ignoreCase = true) },
            )
            val logged = Runtime.getRuntime().exec(arrayOf("logcat", "-d")).inputStream.bufferedReader().readText()
            assertFalse("the token reached the log", logged.contains(TOKEN))
            assertFalse("a stream address with a token reached the log", logged.contains("ApiKey=", ignoreCase = true))
        }
    }

    @Test
    fun over_mobile_data_a_film_plays_converted_at_the_cap_and_changes_quality_where_it_is() {
        // The phone's default over mobile data, whatever network the emulator is on.
        SharedPlayerPrefs(instrumentation.targetContext.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE))
            .mobileQuality = MOBILE_DATA_QUALITY
        play(ROUTES, conversion(), metered = true) { server ->
            converted(server, "/videos/$FILM/master.m3u8")
            waitForSubtitle(SubtitleInk.Yellow, "capped-playing")
            pause()
            // On a slow runner the film, twenty seconds long, may be at its end by now: nothing would
            // be left to play at the new quality.
            while (elapsed() > 12) {
                val late = elapsed()
                rule.onNode(hasContentDescription("Back 10 seconds")).performClick()
                waitFor("Back 10 seconds did not move back from ${clock(late.toDouble())}", 20_000) { elapsed() < late }
            }
            // Paused at its end, the press on the button played it again.
            if (rule.onAllNodes(hasContentDescription("Pause")).fetchSemanticsNodes().isNotEmpty()) pause()
            assertTrue("the line does not say the cap", shown("converted, 8 Mb/s"))
            val at = elapsed()
            assertTrue("the film is still at its start: ${clock(at.toDouble())}", at > 0)
            screenshot("converted-at-the-cap")
            assertFalse(
                "the file itself was opened",
                server.requests.toList().any { it.startsWith("GET /Videos/$FILM/stream") },
            )

            openSettings()
            assertTrue(
                "8 Mb/s is not the quality checked",
                rule.onAllNodes(hasText("8 Mb/s") and isSelected()).fetchSemanticsNodes().isNotEmpty(),
            )
            screenshot("quality-sheet")
            val playlists = { server.requests.toList().count { it.startsWith("GET /videos/$FILM/master.m3u8") } }
            val before = playlists()
            rule.onNodeWithText("4 Mb/s").performScrollTo().performClick()
            screenshot("changing")
            waitFor("the conversion at 4 Mb/s was not opened", 90_000) { playlists() > before }
            waitForSubtitle(SubtitleInk.Yellow, "changed-playing")
            showControls()
            waitFor("the line does not say the new cap", 10_000) { shown("converted, 4 Mb/s") }
            assertTrue("the new quality did not go on from ${clock(at.toDouble())}: ${clock(elapsed().toDouble())}", elapsed() >= at)
            screenshot("converted-at-4-mbps")
            assertTrue("a request of the conversion came without the token in its header", server.streamed.toList().all { it })
            assertFalse(
                "the token rides in an address",
                server.requests.toList().any { it.contains(TOKEN) || it.contains("ApiKey", ignoreCase = true) },
            )
            val logged = Runtime.getRuntime().exec(arrayOf("logcat", "-d")).inputStream.bufferedReader().readText()
            assertFalse("the token reached the log", logged.contains(TOKEN))
            assertFalse("a stream address with a token reached the log", logged.contains("ApiKey=", ignoreCase = true))
        }
    }

    @Test
    fun a_redirect_within_the_server_still_plays() {
        // A proxy that moved every address the core makes: the direct play, the conversion's
        // playlist (its segments follow it) and the subtitle file.
        val moved = mapOf(
            "/Videos/$FILM/stream" to "/proxied/$FILM/stream",
            "/videos/$FILM/master.m3u8" to "/proxied/$FILM/master.m3u8",
            "/Videos/$FILM/$SOURCE/Subtitles/4/Stream.srt" to "/proxied/$FILM/Subtitles/4/Stream.srt",
        )
        val files = conversion().mapKeys { (path, _) -> moved[path] ?: path.replace("/videos/$FILM/", "/proxied/$FILM/") }
        play(ROUTES, files, moved) { server ->
            converted(server, "/proxied/$FILM/master.m3u8")
            waitForSubtitle(SubtitleInk.Yellow, "moved-playing")
            showControls()
            assertTrue("the line does not say the server converts it", shown("converted by the server"))
            screenshot("moved-controls")
            assertTrue("no segment was read", server.requests.toList().any { it.contains("/proxied/$FILM/converted-") })
            assertTrue("a request of the conversion came without the token in its header", server.streamed.toList().all { it })
        }
    }

    @Test
    fun a_redirect_to_another_host_carries_no_header() {
        // `localhost` is this phone too, but another host by its name: what a redirect elsewhere looks like.
        // No conversion: the player stops once the direct play did not open.
        val routes = ROUTES + ("/Items/$FILM/PlaybackInfo" to PLAYBACK_INFO.replace(Regex(",\\s*\"TranscodingUrl\":\"[^\"]*\""), ""))
        play(routes, conversion(), moved = mapOf("/Videos/$FILM/stream" to "http://localhost:{port}/Videos/$FILM/elsewhere")) { server ->
            waitFor("the player does not say the film cannot be played", 120_000) { shown("This film cannot be played") }
            settle()
            screenshot("redirected-elsewhere")
            val elsewhere = server.heard.toList().filter { it.host.startsWith("localhost") }
            assertFalse("the token went to another host: ${elsewhere.map { it.line }}", elsewhere.any { it.token })
            assertTrue("the redirect was followed to another host: ${elsewhere.map { it.line }}", elsewhere.isEmpty())
        }
    }

    /**
     * Waits until mpv reads the conversion's [playlist]: the player asks the core every second, on
     * the test's clock, which only [waitFor] moves on.
     */
    private fun converted(server: FakeServer, playlist: String) =
        waitFor("the conversion was not opened", 90_000) {
            server.requests.toList().any { it.startsWith("GET $playlist") }
        }

    /** The files of the conversion, a broken direct play's and the subtitle's, by the path the server serves them at. */
    private fun conversion(): Map<String, File> {
        val cache = instrumentation.targetContext.cacheDir
        val assets = instrumentation.context.assets
        fun copied(asset: String, name: String = asset) = File(cache, name).also { file ->
            assets.open(asset).use { from -> file.outputStream().use { from.copyTo(it) } }
        }
        val broken = File(cache, "broken.mkv").apply { writeText("not a film, ".repeat(4096)) }
        // The playlist names its segments by their name alone, relative to it, as Jellyfin's do.
        val playlist = File(cache, "converted.m3u8").apply {
            writeText(assets.open("converted.m3u8").bufferedReader().readLines().joinToString("\n") { line ->
                if (line.isBlank() || line.startsWith("#")) line else line.substringAfterLast('/')
            } + "\n")
        }
        val segments = assets.list("").orEmpty().filter { it.startsWith("converted-") && it.endsWith(".ts") }
        return mapOf(
            "/Videos/$FILM/stream" to broken,
            "/videos/$FILM/master.m3u8" to playlist,
            "/Videos/$FILM/$SOURCE/Subtitles/4/Stream.srt" to copied("plain.srt"),
        ) + segments.associate { "/videos/$FILM/$it" to copied(it) }
    }

    /**
     * Plays the film of a fake server answering [routes] with [files], signed in as the phone would
     * be, its [moved] paths redirected (`{port}`: the server's own); [check] runs while it plays.
     */
    private fun play(
        routes: Map<String, Any>,
        files: Map<String, File>,
        moved: Map<String, String> = emptyMap(),
        metered: Boolean = false,
        check: (FakeServer) -> Unit,
    ) {
        val port = java.net.ServerSocket(0).use { it.localPort }
        val located = moved.mapValues { (_, to) -> to.replace("{port}", "$port") }
        FakeServer(routes, files = files, token = TOKEN, port = port, moved = located).use { server ->
            val core = rule.activity.core as RustCore
            core.signIn(server.address, USER, PASSWORD)
            rule.runOnUiThread {
                rule.activity.setContent { BobineTheme { PlayFromServer(RustPlayer(core), PlayRequest(FILM), onClose = {}, metered = Metered { metered }) } }
            }
            check(server)
        }
    }

    private companion object {
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILM = "f0000000000000000000000000000001"
        const val SOURCE = "5a000000000000000000000000000001"
        const val SESSION = "9c0ffee09c0ffee09c0ffee09c0ffee0"

        /** The film's one version: its picture and sound, and a subtitle file beside it, shown first. */
        const val VERSION = """{"Id":"$SOURCE","Name":"Invented 480p","Container":"mkv","MediaStreams":[
            {"Type":"Video","Index":0,"Codec":"h264","Width":640,"Height":480},
            {"Type":"Audio","Index":1,"Codec":"aac","Language":"eng"},
            {"Type":"Subtitle","Index":4,"Codec":"subrip","Language":"eng","Title":"Beside","IsExternal":true,"IsDefault":true}],
            "DefaultSubtitleStreamIndex":4,
            "TranscodingUrl":"/videos/$FILM/master.m3u8?MediaSourceId=$SOURCE&PlaySessionId=$SESSION"}"""

        /** What the server answers for a play or a conversion: the same, Jellyfin's conversion address included. */
        const val PLAYBACK_INFO = """{"MediaSources":[$VERSION],"PlaySessionId":"$SESSION"}"""

        /** Never started: it plays from the start, with no choice to make. */
        val ROUTES = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/Items/$FILM" to """{"Id":"$FILM","Name":"The Invented Harbour","Type":"Movie","ProductionYear":2024,"RunTimeTicks":200000000,
                "UserData":{"PlaybackPositionTicks":0,"PlayCount":0,"Played":false},"MediaSources":[$VERSION]}""",
            "/Items/$FILM/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$FILM/PlaybackInfo" to PLAYBACK_INFO,
            "/Sessions/Playing" to "",
            "/Sessions/Playing/Progress" to "",
            "/Sessions/Playing/Stopped" to "",
            "/Videos/ActiveEncodings" to "",
        )
    }
}
