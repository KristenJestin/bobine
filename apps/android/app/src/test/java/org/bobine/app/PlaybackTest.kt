package org.bobine.app

import android.net.Uri
import org.junit.Assert.assertEquals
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
}
