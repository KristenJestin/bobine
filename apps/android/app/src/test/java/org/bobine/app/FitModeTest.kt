package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Test

class FitModeTest {
    private val mpv = FakeMpv()
    private val playback = Playback(mpv, FakeDocuments(emptyMap()))

    @Test
    fun the_fit_mode_cycles_fit_fill_stretch() {
        assertEquals(FitMode.Fit, playback.state.value.fitMode)
        val seen = (1..3).map {
            playback.cycleFitMode()
            Triple(playback.state.value.fitMode, mpv.properties["keepaspect"], mpv.properties["panscan"])
        }
        assertEquals(
            listOf(
                Triple(FitMode.Fill, "yes", "1.0"),
                Triple(FitMode.Stretch, "no", "0.0"),
                Triple(FitMode.Fit, "yes", "0.0"),
            ),
            seen,
        )
    }

    @Test
    fun a_fit_mode_is_chosen_from_the_settings() {
        playback.zoomBy(2f)
        playback.setFitMode(FitMode.Stretch)
        assertEquals(FitMode.Stretch, playback.state.value.fitMode)
        assertEquals("no", mpv.properties["keepaspect"])
        assertEquals(1f, playback.state.value.zoom)
    }

    @Test
    fun a_new_fit_mode_starts_unzoomed() {
        playback.zoomBy(2f)
        assertEquals("1.000", mpv.properties["video-zoom"])
        playback.cycleFitMode()
        assertEquals(1f, playback.state.value.zoom)
        assertEquals("0.000", mpv.properties["video-zoom"])
    }

    @Test
    fun subtitles_stay_inside_the_screen_in_every_fit_mode() {
        val onScreen = mapOf("sub-use-margins" to "yes", "sub-ass-force-margins" to "yes", "blend-subtitles" to "no")
        assertEquals(onScreen, MpvOptions.initial().toMap().filterKeys { it in onScreen })
        for (mode in FitMode.entries) {
            for (zoom in listOf(1f, 2.5f, MAX_ZOOM)) {
                assertEquals("$mode at $zoom", onScreen, MpvOptions.view(mode, zoom).toMap().filterKeys { it in onScreen })
            }
        }
        // And on the player itself, after each mode and a pinch.
        repeat(3) {
            playback.cycleFitMode()
            playback.zoomBy(2f)
            assertEquals(onScreen, mpv.properties.filterKeys { it in onScreen })
        }
    }
}
