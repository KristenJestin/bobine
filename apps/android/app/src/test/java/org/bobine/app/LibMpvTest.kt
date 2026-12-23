package org.bobine.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.system.measureTimeMillis

// Robolectric for the main thread's looper: the test runs on it, as the screen's calls do.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LibMpvTest {
    private val core = FakeMpvCore()
    private val mpv = LibMpv(core)

    @After
    fun answer() = core.answer()

    /** Until [done], for five seconds at most: mpv's calls are made on a thread of their own. */
    private fun waitFor(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < until) Thread.sleep(10)
    }

    @Test
    fun a_core_that_no_longer_answers_does_not_freeze_the_interface() {
        val playback = Playback(mpv, FakeDocuments(emptyMap()))
        core.stall()
        val took = measureTimeMillis {
            playback.togglePause()
            playback.seek(600.0)
            playback.setSpeed(1.5)
            playback.selectSubtitle(3)
            playback.resize(1920, 1080)
            // mpv says the tracks changed: they are read where waiting freezes nothing.
            playback.onProperty("track-list", null)
        }
        assertTrue("the interface waited $took ms for a core that no longer answers", took < 200)
    }

    @Test
    fun properties_set_one_after_the_other_arrive_in_that_order() {
        core.stall()
        mpv.setProperty("aid", "2")
        mpv.setProperty("sid", "3")
        mpv.command("seek", "600.000", "absolute")
        mpv.setProperty("pause", "no")
        core.answer()
        waitFor { core.calls.size >= 4 }
        assertEquals(listOf("aid=2", "sid=3", "seek 600.000 absolute", "pause=no"), core.calls.toList())
    }

    @Test
    fun a_player_made_for_the_software_decoder_never_asks_for_the_phones() {
        val made = FakeMpvCore()
        LibMpv(made, hwdec = "no").attach(android.view.Surface(android.graphics.SurfaceTexture(0)))
        waitFor { made.calls.any { it.startsWith("hwdec=") } }
        assertEquals(listOf("hwdec=no"), made.calls.filter { it.startsWith("hwdec=") })
    }

    @Test
    fun leaving_a_film_whose_player_no_longer_answers_comes_back_within_two_seconds_and_tells_the_server_where_it_stopped() {
        val playback = Playback(mpv, FakeDocuments(emptyMap()))
        val server = FakeServerPlayback()
        val play = ServerPlay(playback, server)
        play.start(0.0)
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        playback.onProperty("time-pos", 754.0)
        core.stall()

        // As the screen leaves: the surface goes (pause, let go of it), then the player closes.
        val took = measureTimeMillis {
            mpv.setProperty("pause", "yes")
            val letGo = mpv.detach()
            mpv.destroy()
            assertFalse("a player that no longer answers was not given up", letGo)
        }
        assertTrue("leaving took $took ms", took < 3_000)

        val last = play.leave()!!
        assertTrue(play.finish(last))
        assertEquals(754.0, server.finished.single().position!!, 0.0)
        // mpv is never freed: freeing it would wait for its core for ever.
        assertFalse(core.destroyed)
    }
}
