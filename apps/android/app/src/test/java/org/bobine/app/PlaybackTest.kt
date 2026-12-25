package org.bobine.app

import android.net.Uri
import org.bobine.core.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Robolectric for `Uri`: the picker gives content URIs.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackTest {
    private val film = Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMovies%2FA%20Film.mkv")
    private val subtitles = Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMovies%2FA%20Film.fr.srt")
    private val documents = FakeDocuments(mapOf(film to (41 to "A Film.mkv"), subtitles to (57 to "A Film.fr.srt")))
    private val mpv = FakeMpv()
    private val playback = Playback(mpv, documents)

    @Test
    fun a_picked_file_opens_by_its_descriptor() {
        playback.open(film)
        assertEquals(listOf(film), documents.opened)
        assertEquals(listOf(listOf("loadfile", "fdclose://41")), mpv.commands)
    }

    @Test
    fun an_added_subtitle_file_becomes_the_selected_track() {
        mpv.track(0, id = 1, type = "video")
        mpv.track(1, id = 1, type = "audio", lang = "eng", selected = true)
        mpv.track(2, id = 1, type = "sub", lang = "eng", title = "Full", selected = true)
        playback.refreshTracks()

        playback.addSubtitle(subtitles)

        assertEquals(listOf("sub-add", "fdclose://57", "select", "A Film.fr.srt"), mpv.commands.single())
        val selected = playback.state.value.subtitleTracks.single { it.selected }
        assertEquals("A Film.fr.srt", selected.title)
        assertEquals(2, playback.state.value.subtitleTracks.size)
    }

    @Test
    fun mpv_waiting_for_the_network_says_how_full_its_cache_is() {
        assertTrue("the cache's filling is not followed", "cache-buffering-state" in observedProperties)
        playback.onProperty("paused-for-cache", true)
        playback.onProperty("cache-buffering-state", 42L)
        assertTrue(playback.state.value.buffering)
        assertEquals(42L, playback.state.value.cacheFilling)
    }

    @Test
    fun subtitles_rise_above_the_controls_while_they_show() {
        // mpv's `sub-pos` is a whole percent of the screen's height, 100 at the bottom.
        playback.raiseSubtitles(0.25f)
        assertEquals("75", mpv.properties["sub-pos"])
        // Rounded up, so the subtitle never ends up under the controls' edge.
        playback.raiseSubtitles(0.125f)
        assertEquals("87", mpv.properties["sub-pos"])
        playback.raiseSubtitles(0f)
        assertEquals("100", mpv.properties["sub-pos"])
    }

    @Test
    fun skipping_ten_seconds_seeks_from_where_the_film_is() {
        playback.onProperty("duration", 1200.0)
        playback.onProperty("time-pos", 30.0)
        playback.skipBy(10.0)
        assertEquals(listOf("seek", "40.000", "absolute"), mpv.commands.lastOrNull())
        // Never before the start, nor past the end.
        playback.onEvent(MpvEvent.PLAYBACK_RESTART)
        playback.onProperty("time-pos", 4.0)
        playback.skipBy(-10.0)
        assertEquals(listOf("seek", "0.000", "absolute"), mpv.commands.lastOrNull())
        // A second before the end: a skip never ends the film by surprise.
        playback.onEvent(MpvEvent.PLAYBACK_RESTART)
        playback.onProperty("time-pos", 1195.0)
        playback.skipBy(10.0)
        assertEquals(listOf("seek", "1199.000", "absolute"), mpv.commands.lastOrNull())
    }

    @Test
    fun two_quick_skips_move_by_twenty_seconds() {
        playback.onProperty("duration", 1200.0)
        playback.onProperty("time-pos", 30.0)
        // mpv has not said where it is yet when the second tap comes.
        playback.skipBy(10.0)
        playback.skipBy(10.0)
        assertEquals(listOf("seek", "50.000", "absolute"), mpv.commands.lastOrNull())
        assertEquals(2L, playback.state.value.seeks)
        // Once mpv plays from there, a skip starts from where the film is.
        playback.onEvent(MpvEvent.PLAYBACK_RESTART)
        playback.onProperty("time-pos", 50.0)
        playback.onProperty("time-pos", 53.0)
        playback.skipBy(-10.0)
        assertEquals(listOf("seek", "43.000", "absolute"), mpv.commands.lastOrNull())
    }

    @Test
    fun the_speed_is_set_on_mpv() {
        playback.setSpeed(1.5)
        assertEquals("1.500", mpv.properties["speed"])
        assertEquals(1.5, playback.state.value.speed, 0.0)
    }

    /** mpv drew at [width]×[height]: it sets `osd-width` and `osd-height` as it draws. */
    private fun drawnAt(width: Long, height: Long) {
        playback.onProperty("osd-width", width)
        playback.onProperty("osd-height", height)
    }

    /** mpv plays (`playback-restart`) and its first picture came. */
    private fun plays() {
        playback.onProperty("video-params/w", 640L)
        playback.onProperty("video-params/h", 480L)
        playback.onEvent(MpvEvent.PLAYBACK_RESTART)
    }

    private fun shown(revealed: Boolean = false): Cover = playback.state.value.let { state ->
        cover(state.picture && state.restarted, state.drawnAtSurfaceSize, revealed, sizeWaited = false)
    }

    @Test
    fun mpv_is_told_the_surfaces_size() {
        playback.resize(2400, 1080)
        assertEquals("2400x1080", mpv.properties["android-surface-size"])
        assertEquals(2400L to 1080L, playback.state.value.let { it.surfaceWidth to it.surfaceHeight })
    }

    @Test
    fun a_film_opened_upright_never_shows_a_picture_drawn_for_another_size() {
        // The phone upright: mpv plays and draws for the upright surface.
        playback.resize(1080, 2400)
        plays()
        drawnAt(1080, 2400)
        // The screen turns before mpv draws again: what it drew would be stretched over it.
        playback.resize(2400, 1080)
        assertFalse(playback.state.value.drawnAtSurfaceSize)
        assertEquals(Cover.Opening, shown())
    }

    @Test
    fun the_cover_stays_until_the_picture_is_drawn_at_the_surfaces_size() {
        playback.resize(2400, 1080)
        plays()
        // A picture is there, mpv plays, but nothing was drawn at this size yet.
        assertEquals(Cover.Opening, shown())
        drawnAt(2400, 1000)
        assertEquals(Cover.Opening, shown())
        drawnAt(2400, 1080)
        assertTrue(playback.state.value.drawnAtSurfaceSize)
        assertEquals(Cover.None, shown())
        // Drawn at its size, but not playing yet: still the cover.
        assertEquals(Cover.Opening, cover(ready = false, atSize = true, revealed = false, sizeWaited = false))
    }

    @Test
    fun a_change_of_size_while_a_film_plays_shows_black_not_a_stretched_picture() {
        playback.resize(2400, 1080)
        plays()
        drawnAt(2400, 1080)
        assertEquals(Cover.None, shown(revealed = true))
        // The small window, or the phone turned over: black until mpv draws at the new size.
        playback.resize(960, 432)
        assertEquals(Cover.Black, shown(revealed = true))
        drawnAt(960, 432)
        assertEquals(Cover.None, shown(revealed = true))
    }

    /** The commands that draw mpv's still picture again (#349). */
    private fun redraws() = mpv.commands.count { it.firstOrNull() == "osd-overlay" }

    @Test
    fun a_paused_film_is_drawn_again_once_mpv_took_the_new_size() {
        playback.resize(2272, 1080)
        plays()
        drawnAt(2272, 1080)
        playback.onProperty("pause", true)
        // The small window: mpv draws the still picture once, before the buffer has the new size.
        playback.resize(533, 400)
        assertEquals(0, redraws())
        drawnAt(533, 400)
        assertEquals(1, redraws())
        // Once only: the size said again draws nothing more.
        drawnAt(533, 400)
        assertEquals(1, redraws())
    }

    @Test
    fun an_ended_film_is_drawn_again_once_mpv_took_the_new_size() {
        playback.resize(533, 400)
        plays()
        drawnAt(533, 400)
        playback.onProperty("eof-reached", true)
        playback.resize(2272, 1080)
        drawnAt(2272, 1080)
        assertEquals(1, redraws())
    }

    @Test
    fun a_playing_film_is_not_drawn_again_after_a_change_of_size() {
        playback.resize(2272, 1080)
        plays()
        drawnAt(2272, 1080)
        playback.resize(533, 400)
        drawnAt(533, 400)
        assertEquals(0, redraws())
    }

    @Test
    fun the_same_size_said_again_draws_nothing_more() {
        playback.resize(533, 400)
        plays()
        drawnAt(533, 400)
        playback.onProperty("pause", true)
        playback.resize(533, 400)
        drawnAt(533, 400)
        assertEquals(0, redraws())
    }

    @Test
    fun a_new_quality_as_wide_as_the_one_before_shows_its_picture() {
        playback.openStream(Stream("http://server.test/8", null), 0.0, emptyList())
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        plays()
        // Another stream of the same film: mpv says a property only when it changed, and this one
        // came so fast that the width never did.
        playback.openStream(Stream("http://server.test/4", null), 10.0, emptyList())
        // The end of the stream before, late: not the new one's picture.
        playback.onEvent(MpvEvent.PLAYBACK_RESTART)
        assertFalse(playback.state.value.picture)
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        assertFalse(playback.state.value.picture)
        playback.onEvent(MpvEvent.PLAYBACK_RESTART)
        assertTrue("the turning mark stays over a film that plays", playback.state.value.picture)
    }

    @Test
    fun each_stream_opened_is_counted() {
        playback.open(film)
        assertEquals(1, playback.state.value.opened)
        playback.openStream(Stream("http://server.test/8", null), 0.0, emptyList())
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        plays()
        // Another quality, loaded and playing before the screen's next frame: only the count says
        // it is another stream.
        playback.openStream(Stream("http://server.test/4", null), 10.0, emptyList())
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        plays()
        assertEquals(3, playback.state.value.opened)
    }

    @Test
    fun the_cover_never_hides_a_playing_film_for_good() {
        // mpv plays, but never says it drew at the surface's size: once waited, the picture shows.
        assertEquals(Cover.None, cover(ready = true, atSize = false, revealed = false, sizeWaited = true))
        assertEquals(Cover.None, cover(ready = true, atSize = false, revealed = true, sizeWaited = true))
        // Not before mpv plays.
        assertEquals(Cover.Opening, cover(ready = false, atSize = false, revealed = false, sizeWaited = true))
    }
}
