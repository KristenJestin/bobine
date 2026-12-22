package org.bobine.app

import androidx.activity.ComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The small floating window a playing film keeps on in when the app is left (#235). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmallWindowTest {
    private val mpv = FakeMpv()
    private val playback = Playback(mpv, FakeDocuments(emptyMap()))

    /** mpv loaded the film and shows it at [position], playing. */
    private fun shows(position: Double) {
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        playback.onProperty("video-params/w", 1920L)
        playback.onProperty("video-params/h", 800L)
        playback.onProperty("duration", 6600.0)
        playback.onProperty("time-pos", position)
        playback.onProperty("pause", false)
    }

    @Test
    fun leaving_the_app_while_a_film_plays_keeps_it_in_the_small_window() {
        shows(12.0)
        assertTrue(keepsInSmallWindow(playback.state.value, failed = false))
    }

    @Test
    fun leaving_the_app_while_it_is_paused_does_not_open_the_small_window() {
        shows(12.0)
        playback.onProperty("pause", true)
        assertFalse("a paused film went into the small window", keepsInSmallWindow(playback.state.value, failed = false))
        // Nor a film that has not loaded, ended, or does not play.
        playback.onProperty("pause", false)
        assertFalse(keepsInSmallWindow(playback.state.value, failed = true))
        playback.onProperty("eof-reached", true)
        assertFalse(keepsInSmallWindow(playback.state.value, failed = false))
        assertFalse(keepsInSmallWindow(PlayerState(), failed = false))
    }

    @Test
    fun closing_the_small_window_reports_where_the_film_stopped() {
        val opened = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = opened.get()
        val server = FakeServerPlayback()
        val play = ServerPlay(playback, server).also { it.start(0.0) }
        shows(1234.0)
        // What the screen's Back does: the server is told once.
        val window = SmallWindow(activity, { emptyList() }) { play.leave()?.let(play::finish) }
        window.start()
        val configuration = activity.resources.configuration

        activity.onPictureInPictureModeChanged(true, configuration)
        assertTrue(window.shown)
        // Grown back to full screen, the activity still showing: the film plays on.
        activity.onPictureInPictureModeChanged(false, configuration)
        assertFalse(window.shown)
        assertTrue("the film stopped when it came back full screen", server.finished.isEmpty())

        activity.onPictureInPictureModeChanged(true, configuration)
        playback.onProperty("time-pos", 1300.0)
        // Closed: the activity stops, then leaves the small window.
        opened.pause().stop()
        activity.onPictureInPictureModeChanged(false, configuration)
        assertEquals(1300.0, server.finished.single().position!!, 0.0)
        window.stop()
    }
}
