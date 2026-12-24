package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The logo of the start (#313): its timeline, a plain function of the time, and when it plays. */
class StartLogoTest {
    private val width = 1080f
    private val height = 2400f

    /** The Home's mark: 28 dp at the top left, on a phone of 2.75 px per dp. */
    private val home = LogoPlace.of(left = 44f, top = 170f, size = 77f)

    private fun at(ms: Float, target: LogoPlace? = home) = logoFrame(ms, width, height, target)

    @Test
    fun the_arc_is_at_0_at_the_start_and_250_from_620_ms() {
        assertEquals(0f, at(0f).sweep, 0.001f)
        assertEquals(0f, at(40f).sweep, 0.001f)
        // Slow, fast, slow: half way at the middle of its time.
        assertEquals(125f, at(330f).sweep, 0.01f)
        assertEquals(250f, at(620f).sweep, 0.001f)
        assertEquals(250f, at(1300f).sweep, 0.001f)
    }

    @Test
    fun the_turn_ends_upright() {
        assertEquals(-400f, at(0f).turn, 0.001f)
        // Fast, then slowing down: most of it done by the middle of its time.
        assertTrue("the turn is not fast first: ${at(360f).turn}", at(360f).turn > -100f)
        assertEquals(0f, at(720f).turn, 0.001f)
        assertEquals(0f, at(1300f).turn, 0.001f)
    }

    @Test
    fun the_ball_and_the_holes_pop_with_an_overshoot() {
        assertEquals(0f, at(0f).ball, 0.001f)
        assertEquals(0f, at(0f).ring, 0.001f)
        assertTrue("the ball does not overshoot: ${at(80f).ball}", at(80f).ball > 1f)
        assertEquals(1f, at(160f).ball, 0.001f)
        assertEquals(1f, at(160f).ring, 0.001f)
        // One after the other, 80 ms apart.
        at(300f).holes.forEach { assertEquals(0f, it, 0.001f) }
        val popping = at(400f).holes
        assertTrue("the holes do not pop in turn: $popping", popping[0] > popping[1] && popping[1] > popping[2])
        assertEquals(0f, at(460f).holes[2], 0.001f)
        at(680f).holes.forEach { assertEquals(1f, it, 0.001f) }
    }

    @Test
    fun at_the_middle_the_mark_is_45_percent_of_the_narrow_side() {
        val middle = at(700f).place
        assertEquals(width / 2, middle.x, 0.001f)
        assertEquals(height / 2, middle.y, 0.001f)
        // The ring, 172 units across.
        assertEquals(0.45f * width, middle.unit * 172f, 0.01f)
        assertEquals(1f, at(700f).ground, 0.001f)
    }

    @Test
    fun the_last_frame_of_the_flight_is_exactly_the_target() {
        for (ms in listOf(1240f, 1300f)) {
            val frame = at(ms)
            assertEquals(home, frame.place)
            assertEquals(0f, frame.ground, 0.001f)
            assertEquals(1f, frame.alpha, 0.001f)
        }
        // A straight line: half way at the middle of its time.
        val half = at(1000f).place
        assertEquals((width / 2 + home.x) / 2, half.x, 0.01f)
        assertEquals((height / 2 + home.y) / 2, half.y, 0.01f)
    }

    @Test
    fun the_ground_fades_from_860_to_1220_ms() {
        assertEquals(1f, at(860f).ground, 0.001f)
        assertEquals(0.5f, at(1040f).ground, 0.001f)
        assertEquals(0f, at(1220f).ground, 0.001f)
    }

    @Test
    fun without_a_mark_to_land_on_it_fades_with_the_ground_growing_a_little() {
        val before = at(760f, target = null)
        assertEquals(1f, before.alpha, 0.001f)
        val end = at(1240f, target = null)
        assertEquals(0f, end.alpha, 0.001f)
        assertEquals(width / 2, end.place.x, 0.001f)
        assertEquals(height / 2, end.place.y, 0.001f)
        assertEquals(before.place.unit * 1.15f, end.place.unit, 0.001f)
    }

    @Test
    fun the_target_is_the_middle_of_the_drawable_mark() {
        // The drawing's middle, 100,100 of 200, falls at 87.44,80.04 of the mark's viewport of 160.
        val place = LogoPlace.of(left = 16f, top = 40f, size = 160f)
        assertEquals(16f + 87.44f, place.x, 0.01f)
        assertEquals(40f + 80.04f, place.y, 0.01f)
        assertEquals(0.8434f, place.unit, 0.0001f)
    }

    @Test
    fun the_pages_mark_is_hidden_until_the_logo_takes_its_place() {
        val logo = StartLogoState()
        assertFalse("the page's mark shows before the logo flies", logo.markShown)
        logo.flying = true
        logo.landing = home
        assertFalse("the page's mark shows while the logo flies to it", logo.markShown)
        logo.over = true
        assertTrue("the page's mark does not show once the logo is over", logo.markShown)
    }

    @Test
    fun with_no_mark_to_land_on_a_mark_that_comes_after_shows_with_its_page() {
        val logo = StartLogoState()
        logo.flying = true
        assertTrue("the page's mark stays hidden while the logo fades with nowhere to land", logo.markShown)
    }

    @Test
    fun a_cold_start_from_the_icon_plays_it() {
        assertTrue(StartLogo.plays(rebuilt = false, launcher = true, tapped = false, film = false, animations = true))
    }

    @Test
    fun an_activity_rebuilt_does_not_play_it() {
        assertFalse(StartLogo.plays(rebuilt = true, launcher = true, tapped = false, film = false, animations = true))
    }

    @Test
    fun a_notification_does_not_play_it() {
        assertFalse(StartLogo.plays(rebuilt = false, launcher = true, tapped = true, film = false, animations = true))
        // A notification's intent is not the launcher's.
        assertFalse(StartLogo.plays(rebuilt = false, launcher = false, tapped = false, film = false, animations = true))
    }

    @Test
    fun a_film_given_does_not_play_it() {
        assertFalse(StartLogo.plays(rebuilt = false, launcher = true, tapped = false, film = true, animations = true))
    }

    @Test
    fun animations_off_do_not_play_it() {
        assertFalse(StartLogo.plays(rebuilt = false, launcher = true, tapped = false, film = false, animations = false))
    }
}
