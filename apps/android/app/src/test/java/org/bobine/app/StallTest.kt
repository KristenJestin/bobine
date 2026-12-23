package org.bobine.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric for the main thread's looper: the watch runs on it, as the screen's does.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StallTest {
    /** Milliseconds; read from `mpv-calls` too, where an answer of mpv is heard. */
    @Volatile private var clock = 1_000_000L
    private val cores = mutableListOf<FakeMpvCore>()
    private val server = FakeServerPlayback()

    @After
    fun answer() = cores.forEach { it.answer() }

    /** An mpv whose core no longer answers, as behind a decoder that stalled. */
    private fun stalled(): Mpv = LibMpv(FakeMpvCore().also { it.stall(); cores += it })

    /** The film of the server opened at [start] seconds on [mpv] plays, mpv's last word at [at]. */
    private fun playing(mpv: Mpv, start: Double, at: Double): Pair<Playback, ServerPlay> {
        val playback = Playback(mpv, FakeDocuments(emptyMap()), now = { clock })
        val play = ServerPlay(playback, server)
        play.start(start)
        heard(playback, at)
        return playback to play
    }

    private fun heard(playback: Playback, at: Double) {
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        playback.onProperty("pause", false)
        playback.onProperty("time-pos", at)
    }

    /** Ten seconds without a word: the watch asks mpv, then waits two seconds for its answer. */
    private fun silence(playback: Playback): Watch {
        clock += STALL_MS
        assertEquals("the film was taken for stalled before mpv was asked", Watch.Plays, playback.watch())
        clock += 2_000
        return playback.watch()
    }

    @Test
    fun a_stalled_decoder_goes_on_with_the_software_one_from_the_same_place() {
        val (playback, play) = playing(stalled(), 600.0, 754.0)
        clock += STALL_MS - 1
        assertEquals(Watch.Plays, playback.watch())
        clock += 1
        assertEquals(Watch.Software(754.0), silence(playback))

        // The screen makes an mpv for the software decoder: the film opens on it where it was.
        val software = FakeMpv()
        playback.use(software, software = true)
        play.reopen(754.0)
        assertEquals("754.000", software.properties["start"])
        assertEquals(listOf("loadfile", STREAM), software.commands.last())
        assertEquals("the server was told a new start", listOf(600.0), server.begun)
        // Opening again is not a stall.
        clock += 60_000
        assertEquals(Watch.Plays, playback.watch())
    }

    @Test
    fun a_paused_or_buffering_film_is_not_taken_for_a_stalled_one() {
        val (playback, _) = playing(stalled(), 0.0, 30.0)
        playback.onProperty("pause", true)
        clock += 60_000
        assertEquals("a paused film was taken for a stalled one", Watch.Plays, playback.watch())

        playback.onProperty("pause", false)
        playback.onProperty("paused-for-cache", true)
        clock += 60_000
        assertEquals("a buffering film was taken for a stalled one", Watch.Plays, playback.watch())

        playback.onProperty("paused-for-cache", false)
        assertEquals(Watch.Software(30.0), silence(playback))
    }

    @Test
    fun a_film_waiting_for_its_server_after_a_seek_is_not_taken_for_a_stalled_one() {
        // mpv waits for the server's conversion after a seek: it says nothing, but answers at once.
        val (playback, _) = playing(FakeMpv(), 0.0, 30.0)
        playback.seek(900.0)
        repeat(60) {
            clock += 1_000
            assertEquals("a film waiting for its server was taken for a stalled one, ${it + 1} s after the seek", Watch.Plays, playback.watch())
        }
    }

    @Test
    fun a_film_whose_software_decoder_stalls_too_stopped_playing() {
        val (playback, play) = playing(stalled(), 0.0, 30.0)
        assertEquals(Watch.Software(30.0), silence(playback))

        playback.use(stalled(), software = true)
        play.reopen(30.0)
        heard(playback, 31.0)
        assertEquals(Watch.Stopped, silence(playback))
    }

    @Test
    fun a_film_paused_while_its_decoder_stalled_goes_on_paused() {
        val (playback, play) = playing(stalled(), 0.0, 30.0)
        // The pause never comes back from a stalled mpv.
        playback.pause()
        assertEquals(Watch.Software(30.0), silence(playback))

        val software = FakeMpv()
        playback.use(software, software = true)
        play.reopen(30.0)
        assertEquals("yes", software.properties["pause"])
        assertTrue("the film shows as playing", playback.state.value.paused)
    }
}
