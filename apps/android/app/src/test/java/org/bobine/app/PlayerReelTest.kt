package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player's mark (#345): its poses, plain functions of the seconds and the state. */
class PlayerReelTest {
    private val none = listOf<Float?>(null, null, null)

    @Test
    fun a_film_that_opens_slowly_lights_a_hole_at_each_step() {
        // The server answered at once, the file loaded at 1.5 s, the picture ready at 2.6 s.
        val done = listOf(0f, 1.5f, 2.6f)
        val first = openingPose(1.4f, done)
        assertTrue("the first hole is not lit once the server answered: ${first.holesAlpha}", first.holesAlpha[0] > 0.9f)
        assertTrue("the second hole is lit before the file loaded: ${first.holesAlpha}", first.holesAlpha[1] < 0.3f)
        val second = openingPose(2.5f, done)
        assertTrue("the second hole is not lit once the file loaded: ${second.holesAlpha}", second.holesAlpha[1] > 0.9f)
        assertTrue("the third hole is lit before the picture: ${second.holesAlpha}", second.holesAlpha[2] < 0.3f)
        val ready = openingPose(3.2f, done)
        assertEquals("the arc is not full once the picture is ready", 360f, ready.sweep, 0.5f)
        assertTrue("the third hole is not lighting once the picture is ready: ${ready.holesAlpha}", ready.holesAlpha[2] > 0.5f)
    }

    @Test
    fun between_two_steps_the_arc_creeps_but_never_reaches_the_next() {
        val done = listOf<Float?>(0f, null, null)
        assertTrue("the arc stands still after a step", openingProgress(1f, done) > openingProgress(0.5f, done))
        // Waiting for ever, at most 60 % of the way to the next step.
        assertEquals(1f / 3 + 0.6f / 3, openingProgress(60f, done), 0.001f)
        assertTrue("the arc lies about a step", openingProgress(60f, done) < 2f / 3)
        // Before the server answers, the same.
        assertEquals(0.6f / 3, openingProgress(60f, none), 0.001f)
        // A step comes in a glide, never a jump.
        val step = listOf(0f, 1f, null)
        assertTrue("a step jumps", smoothOpening(1.03f, step) < openingProgress(1.03f, step) - 0.05f)
        assertEquals("the glide does not end on the step", openingProgress(4f, step), smoothOpening(4f, step), 0.001f)
    }

    @Test
    fun a_downloaded_film_has_its_first_step_lit_at_once() {
        // The playback was given before the screen opened: done at its first moment.
        val pose = openingPose(0f, listOf(0f, null, null))
        assertEquals(120f, pose.sweep, 0.01f)
        assertTrue("the first hole is not lit at once: ${pose.holesAlpha}", pose.holesAlpha[0] > 0.5f)
        assertEquals("still, the first step is lit whole", 1f, openingStill(1).holesAlpha[0], 0.001f)
    }

    @Test
    fun the_opening_circle_opens_over_the_playing_film_in_600_ms() {
        val done = listOf(0f, 1f, 2f)
        val start = openingEnd(2f, 0f, done)
        assertEquals("the circle is open before its time", 0f, start.open, 0f)
        assertEquals(1f, start.words, 0f)
        val filled = openingEnd(2.2f, 0.2f, done)
        assertEquals("the arc is not full as the end begins", 360f, filled.pose.sweep, 0.001f)
        val gone = openingEnd(2.3f, 0.3f, done)
        assertEquals("the holes are still there", 0f, gone.pose.holes.max(), 0.001f)
        assertEquals("the ball is still there", 0f, gone.pose.ballSize, 0.001f)
        assertEquals("the title is still there", 0f, gone.words, 0.001f)
        val half = openingEnd(2.55f, 0.55f, done)
        assertEquals("not half open in the middle of its 600 ms", 0.5f, half.open, 0.01f)
        assertEquals(1f, openingEnd(2.85f, OPENING_END_S, done).open, 0f)
        // Whole, the hole through the ring reaches the screen's corners.
        val reach = 1000f
        assertEquals(reach, openingMarkRadius(1f, 28f, reach) * HOLE_SHARE, 0.01f)
        assertEquals(28f, openingMarkRadius(0f, 28f, reach), 0.01f)
    }

    @Test
    fun a_stream_opening_again_gets_a_new_cover_in_the_same_composition() {
        val openings = Openings()
        val first = openings.count(opening = true)
        assertEquals("the first opening changes its count once it shows", first, openings.count(opening = true))
        assertEquals(first, openings.count(opening = false))
        // The film goes on with another mpv: a new cover at once.
        assertEquals(first + 1, openings.count(opening = true))
        assertEquals(first + 1, openings.count(opening = true))
    }

    @Test
    fun a_film_that_opens_fast_shows_no_mark() {
        assertEquals(400L, MARK_AFTER_MS)
    }

    @Test
    fun a_wait_for_the_network_shows_the_mark_after_400_ms_its_filling_never_going_back() {
        assertFalse("a seek that ends within 400 ms shows the mark", waitShows(399))
        assertTrue(waitShows(400))
        val wait = NetworkWait()
        wait.see(buffering = true, percent = 10)
        wait.see(buffering = true, percent = 45)
        wait.see(buffering = true, percent = 30)
        assertEquals("the filling went back", 0.45f, wait.filling, 0.001f)
        assertEquals("the arc is not the filling", 0.45f * 360f, networkPose(1f, wait.filling, null).sweep, 0.01f)
        wait.see(buffering = false, percent = 100)
        assertFalse(wait.waiting)
        // The next wait starts empty.
        wait.see(buffering = true, percent = 5)
        assertEquals(0.05f, wait.filling, 0.001f)
    }

    @Test
    fun once_the_film_goes_on_the_holes_jump_once_and_the_mark_fades() {
        val jump = networkPose(3f, 0.8f, goneFor = END_S / 2)
        assertEquals(360f, jump.sweep, 0f)
        assertTrue("the holes do not jump: ${jump.holes}", jump.holes.all { it > 1.4f })
        assertEquals(1f, jump.alpha, 0.001f)
        assertEquals("the mark is still there", 0f, networkPose(3f, 0.8f, goneFor = NETWORK_GONE_S).alpha, 0.001f)
        assertEquals("it comes in a fade", 0f, networkMarkPose(0.2f, null, 0f, 1f, animations = true).alpha, 0.001f)
        assertEquals(1f, networkMarkPose(0.2f, null, 0.3f, 1f, animations = true).alpha, 0.001f)
    }

    @Test
    fun the_next_episode_counted_down_empties_the_mark_a_hole_going_out_at_each_third() {
        val full = countdownPose(1f)
        assertEquals(360f, full.sweep, 0f)
        assertTrue("a hole is out at first: ${full.holesAlpha}", full.holesAlpha.all { it > 0.99f })
        val two = countdownPose(0.6f)
        assertEquals(0.6f * 360f, two.sweep, 0.01f)
        assertEquals("one hole is not out past the first third", 1, two.holesAlpha.count { it < 0.3f })
        val one = countdownPose(0.3f)
        assertEquals("two holes are not out past the second third", 2, one.holesAlpha.count { it < 0.3f })
        assertTrue("the last hole is not out at the end", countdownPose(0f).holesAlpha.all { it < 0.3f })
        assertEquals("the holes turn while another mark moves", 0f, countdownPose(0.5f, still = true).holesTurn, 0f)
    }

    @Test
    fun with_the_animations_off_nothing_turns_and_each_state_still_reads() {
        val opening = openingStill(2)
        assertEquals(240f, opening.sweep, 0.01f)
        assertEquals(0f, opening.holesTurn, 0f)
        assertTrue("two holes are not lit: ${opening.holesAlpha}", opening.holesAlpha.take(2).all { it > 0.99f } && opening.holesAlpha[2] < 0.3f)
        val waiting = networkMarkPose(0.5f, null, 0f, 7f, animations = false)
        assertEquals(180f, waiting.sweep, 0.01f)
        assertEquals(0f, waiting.holesTurn, 0f)
        assertEquals("a still wait does not fade in", 1f, waiting.alpha, 0f)
    }
}
