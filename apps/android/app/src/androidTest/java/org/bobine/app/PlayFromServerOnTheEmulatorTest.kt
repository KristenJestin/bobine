package org.bobine.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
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

    private fun shown(text: String, substring: Boolean = false) =
        rule.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()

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
            screenshot("loading")

            waitForSubtitle(SubtitleInk.Yellow, "playing")
            // Paused at once: what follows takes as long as the emulator needs, the film waits.
            pause()
            showControls()
            assertTrue("the title is not over the player", shown("The Invented Harbour"))
            assertTrue("the line under the title is not there", shown("2024 · SD · direct play"))
            screenshot("controls")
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

            // Skip intro is offered from 0:06 to 0:16, a second before the intro ends at 0:17. The
            // controls say whole seconds: 0:16 is past the offer, 0:15 still in it. Paused inside
            // it, its offer stays however slow the emulator: the checks, the screenshot and the tap
            // find it there.
            showControls()
            val at = elapsed()
            when {
                at < 6 -> rule.onNode(hasContentDescription("Forward 10 seconds")).performClick()
                at >= 16 -> rule.onNode(hasContentDescription("Back 10 seconds")).performClick()
            }
            waitFor("no Skip intro", 20_000) { shown("Skip intro") }
            screenshot("skip-intro")
            val progress = { synchronized(server.reports) { server.reports.filter { it.first == "/Sessions/Playing/Progress" } } }
            val before = progress().size
            rule.onNodeWithText("Skip intro").performClick()
            waitFor("the server was not told of the seek past the intro", 20_000) {
                progress().drop(before).any { ticks(it) >= 165_000_000 }
            }
            // Then on to its end.
            showControls()
            rule.onNodeWithTag("play-pause").performClick()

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


    @Test
    fun dragging_the_seek_bar_shows_the_thumbnail_of_that_time() {
        play(FILM, film(), ROUTES + mapOf(
            "/Items/$FILM" to FILM_ITEM.replace("PlaybackPositionTicks\":50000000", "PlaybackPositionTicks\":0").replace("\"MediaSources\"", "$TRICKPLAY,\"MediaSources\""),
            "/Videos/$FILM/Trickplay/32/0.jpg" to tile(),
        )) {
            waitForSubtitle(SubtitleInk.Yellow, "playing")
            showControls()
            // Held at three quarters of the bar: 0:00:15 of the film's 20 seconds.
            rule.onNodeWithTag("seek-bar").performTouchInput {
                down(Offset(width * 0.05f, centerY))
                moveTo(Offset(width * 0.4f, centerY))
                moveTo(Offset(width * 0.75f, centerY))
            }
            waitFor("no thumbnail over the seek bar while it is dragged", 15_000) { tagged("thumbnail") }
            settle()
            val shot = screenshot("seek-preview")
            assertTrue("the preview does not say 0:00:15", shown("0:00:15"))
            val box = rule.onNodeWithTag("thumbnail").fetchSemanticsNode().boundsInWindow
            val pixel = shot.getPixel(box.center.x.toInt(), box.center.y.toInt())
            // The tile's second row, the thumbnails from 0:00:10, is orange; its first is blue.
            assertTrue(
                "the thumbnail shown is not the one of 0:00:15: ${Integer.toHexString(pixel)}",
                Color.red(pixel) > 180 && Color.green(pixel) in 70..190 && Color.blue(pixel) < 90,
            )
            rule.onNodeWithTag("seek-bar").performTouchInput { up() }
            waitFor("letting go of the bar did not seek to 0:00:15", 10_000) { elapsed() >= 14 }
        }
    }

    @Test
    fun a_film_that_cannot_play_says_why_and_goes_back() {
        val broken = File(instrumentation.targetContext.cacheDir, "broken.mkv")
        broken.writeText("not a film, ".repeat(4096))
        val closed = AtomicBoolean(false)
        play(FILM, broken, ROUTES + ("/Items/$FILM" to FILM_ITEM.replace("PlaybackPositionTicks\":50000000", "PlaybackPositionTicks\":0")), onClose = { closed.set(true) }) {
            waitFor("the player does not say the film cannot be played", 60_000) { shown("This film cannot be played", substring = true) }
            settle()
            screenshot("error")
            rule.onNodeWithTag("error-back").performClick()
            waitFor("Back did not leave the player", 5_000) { closed.get() }
        }
    }

    @Test
    fun a_server_out_of_reach_says_so_and_tries_again() {
        val film = film()
        val files = mapOf("/Videos/$FILM/stream" to film)
        val first = FakeServer(ROUTES, files = files, token = TOKEN)
        val port = first.port
        try {
            val core = rule.activity.core as RustCore
            core.signIn(first.address, USER, PASSWORD)
            rule.runOnUiThread {
                rule.activity.setContent { BobineTheme { PlayFromServer(RustPlayer(core), PlayRequest(FILM), onClose = {}) } }
            }
            waitFor("no Resume at 0:00:05", 20_000) { shown("Resume at 0:00:05") }
        } finally {
            // The server goes away before the film is read.
            first.close()
        }
        rule.onNodeWithText("Resume at 0:00:05").performClick()
        waitFor("the player does not say the server cannot be reached", 120_000) { shown("The server cannot be reached", substring = true) }
        assertFalse("a server out of reach is said to be a film that cannot play", shown("This film cannot be played", substring = true))
        settle()
        screenshot("out-of-reach")
        // Back is the quiet way out, beside Try again, not a second main action under it.
        val back = rule.onNodeWithTag("error-back").fetchSemanticsNode().boundsInRoot
        val retry = rule.onNodeWithTag("error-retry").fetchSemanticsNode().boundsInRoot
        assertTrue("Back is not beside Try again: $back, $retry", kotlin.math.abs(back.center.y - retry.center.y) < 1f && back.left >= retry.right)

        FakeServer(ROUTES, files = files, token = TOKEN, port = port).use {
            rule.onNodeWithTag("error-retry").performClick()
            waitFor("Try again did not ask the server again", 20_000) { shown("Resume at 0:00:05") }
            screenshot("tried-again")
        }
    }

    @Test
    fun an_episode_shows_its_series_and_its_number() {
        val routes = ROUTES + mapOf(
            "/Items/$EPISODE" to """{"Id":"$EPISODE","Name":"Low Water","Type":"Episode","SeriesName":"Invented Tides",
                "SeriesId":"$SERIES","SeasonId":"$SEASON","ParentIndexNumber":2,"IndexNumber":1,"RunTimeTicks":200000000,
                "UserData":{"PlaybackPositionTicks":0,"PlayCount":0,"Played":false},"MediaSources":[$VERSION]}""",
            "/Items/$EPISODE/PlaybackInfo" to """{"MediaSources":[$VERSION],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
        )
        play(EPISODE, film(), routes) {
            waitForSubtitle(SubtitleInk.Yellow, "playing")
            showControls()
            assertTrue("the series is not the title", shown("Invented Tides"))
            assertTrue("the episode's number and title are not under it", shown("S2 · E1 · Low Water · SD"))
            screenshot("controls")
        }
    }

    /** The film the fake server streams: `film-4x3-h264.mkv`. */
    private fun film(): File {
        val film = File(instrumentation.targetContext.cacheDir, "served.mkv")
        instrumentation.context.assets.open(FILM_4X3).use { from -> film.outputStream().use { from.copyTo(it) } }
        return film
    }

    /**
     * Plays [item] of a fake server answering [routes], [file] as its stream, signed in as the
     * phone would be; [check] runs while it plays.
     */
    private fun play(item: String, file: File, routes: Map<String, Any>, onClose: () -> Unit = {}, check: () -> Unit) {
        FakeServer(routes, files = mapOf("/Videos/$item/stream" to file), token = TOKEN).use { server ->
            val core = rule.activity.core as RustCore
            core.signIn(server.address, USER, PASSWORD)
            rule.runOnUiThread {
                rule.activity.setContent { BobineTheme { PlayFromServer(RustPlayer(core), PlayRequest(item), onClose = onClose) } }
            }
            check()
        }
    }

    /**
     * The one tile of the film's thumbnails: 20 of them, 32 by 18, 10 to a row, so the first row
     * (from 0:00:00) is painted blue and the second (from 0:00:10) orange.
     */
    private fun tile(): ByteArray {
        val picture = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawColor(Color.BLACK)
        canvas.drawRect(0f, 0f, 320f, 18f, Paint().apply { color = Color.rgb(0, 60, 255) })
        canvas.drawRect(0f, 18f, 320f, 36f, Paint().apply { color = Color.rgb(255, 130, 0) })
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILM = "f0000000000000000000000000000001"
        const val SOURCE = "5a000000000000000000000000000001"
        const val EPISODE = "e0000000000000000000000000000021"
        const val SERIES = "50000000000000000000000000000001"
        const val SEASON = "5e000000000000000000000000000002"

        /** The film's thumbnails: one tile of 20, one a second. */
        const val TRICKPLAY = """"Trickplay":{"$SOURCE":{"32":{"Width":32,"Height":18,"TileWidth":10,"TileHeight":10,"ThumbnailCount":20,"Interval":1000}}}"""

        /** The film's one version: the streams of `film-4x3-h264.mkv`. */
        const val VERSION = """{"Id":"$SOURCE","Name":"Invented 480p","Container":"mkv","MediaStreams":[
            {"Type":"Video","Index":0,"Codec":"h264","Width":640,"Height":480},
            {"Type":"Audio","Index":1,"Codec":"aac","Language":"eng"},
            {"Type":"Subtitle","Index":2,"Codec":"subrip","Language":"eng","Title":"Plain","IsDefault":true},
            {"Type":"Subtitle","Index":3,"Codec":"ass","Language":"fre","Title":"Styled"}]}"""

        /** The film, stopped at 0:05 on another device. */
        const val FILM_ITEM = """{"Id":"$FILM","Name":"The Invented Harbour","Type":"Movie","ProductionYear":2024,"RunTimeTicks":200000000,
                "UserData":{"PlaybackPositionTicks":50000000,"PlayCount":0,"Played":false},"MediaSources":[$VERSION]}"""

        /** What Jellyfin answers, invented: the film was stopped at 0:05 on another device. */
        val ROUTES = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/Items/$FILM" to FILM_ITEM,
            "/Items/$FILM/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$FILM/PlaybackInfo" to """{"MediaSources":[$VERSION],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
            "/MediaSegments/$FILM" to """{"Items":[{"Type":"Intro","StartTicks":60000000,"EndTicks":170000000}],"TotalRecordCount":1}""",
            "/Sessions/Playing" to "",
            "/Sessions/Playing/Progress" to "",
            "/Sessions/Playing/Stopped" to "",
        )
    }
}
