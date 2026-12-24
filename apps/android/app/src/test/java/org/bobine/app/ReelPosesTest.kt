package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The mark's poses around a wait (#346): plain functions of the seconds, as the prototype moves them. */
class ReelPosesTest {
    @Test
    fun the_end_fills_the_arc_and_the_three_holes_jump_once() {
        val start = endPose(0f)
        assertEquals(360f, start.sweep, 0f)
        assertEquals(listOf(1f, 1f, 1f), start.holes.rounded())
        val top = endPose(END_S / 2)
        assertEquals("the holes at their highest, half as big again", listOf(1.45f, 1.45f, 1.45f), top.holes.rounded())
        assertEquals("the ball with them", 1.25f, top.ballSize, 0.001f)
        assertEquals(0f, top.holesTurn, 0f)
        assertEquals("once only", listOf(1f, 1f, 1f), endPose(END_S).holes.rounded())
        assertEquals(listOf(1f, 1f, 1f), endPose(5f).holes.rounded())
        assertFalse(ended(END_S / 2))
        assertTrue(ended(END_S))
    }

    @Test
    fun a_hole_lights_at_each_third_of_a_progress() {
        assertEquals("all dim at the start", listOf(0.22f, 0.22f, 0.22f), lit(0f).rounded())
        assertEquals("the first lit past a third", listOf(1f, 0.22f, 0.22f), lit(0.4f).rounded())
        assertEquals("the second past two", listOf(1f, 1f, 0.22f), lit(0.75f).rounded())
        assertEquals(1f, lit(1.06f)[2], 0.001f)
        val lighting = fillingPose(0.85f * 0.6f, 1 / 3f + 0.05f)
        assertTrue("a hole swells as it lights", lighting.holes[0] > 1.2f)
        assertEquals("the others keep their size", 1f, lighting.holes[1], 0.001f)
        assertEquals("the arc is the progress", 360f * (1 / 3f + 0.05f), lighting.sweep, 0.01f)
        assertEquals("the holes keep their notches", notch(0.85f * 0.6f).turn, lighting.holesTurn, 0.001f)
    }

    @Test
    fun still_a_progress_shows_its_arc_and_its_lit_holes() {
        val still = filledPose(0.5f)
        assertEquals(180f, still.sweep, 0.001f)
        assertEquals(listOf(1f, 0.22f, 0.22f), still.holesAlpha.rounded())
        assertEquals(0f, still.holesTurn, 0f)
    }

    @Test
    fun the_server_lost_empties_the_arc_and_the_ball_swings_less_and_less() {
        val first = lostPose(0f)
        assertEquals("from the mark's arc", MARK_ARC, first.sweep, 0.001f)
        assertEquals("the ball at its head", -90f + MARK_ARC, first.ball!!, 0.001f)
        assertEquals("the holes dimmed", listOf(0.25f, 0.25f, 0.25f), first.holesAlpha)
        assertEquals("empty after 0.45 s", 0f, lostPose(0.45f).sweep, 0.001f)
        // The bottom is 90 degrees: the ball passes it one way, then the other, less each time.
        val swings = (0..350).map { lostPose(0.25f + it / 100f).ball!! - 90f }
        val peaks = swings.windowed(3).filter { (a, b, c) -> kotlin.math.abs(b) >= kotlin.math.abs(a) && kotlin.math.abs(b) > kotlin.math.abs(c) }.map { kotlin.math.abs(it[1]) }
        assertTrue("it swings more than twice", peaks.size > 2)
        assertTrue("less and less", peaks.zipWithNext().all { (a, b) -> b < a })
        assertTrue("it passes the bottom", swings.any { it < 0f } && swings.any { it > 0f })
        assertEquals("then still at the bottom", 90f, lostPose(LOST_STILL_S).ball!!, 0f)
        assertEquals(90f, lostPose(60f).ball!!, 0f)
        assertFalse(settled(LOST_STILL_S - 0.01f))
        assertTrue(settled(LOST_STILL_S))
        assertEquals("an arc that was shorter empties from there", 100f, lostPose(0f, sweep = 100f).sweep, 0.001f)
    }

    @Test
    fun try_again_brings_the_ball_back_up_then_it_waits() {
        val first = backPose(0f)
        assertEquals("from the bottom", 90f, first.ball!!, 0.001f)
        assertEquals(0f, first.sweep, 0f)
        assertEquals("dimmed still", 0.25f, first.holesAlpha[0], 0.001f)
        val up = backPose(CLIMB_S - 0.0001f)
        assertEquals("up at the top", -90f, up.ball!!, 0.1f)
        assertEquals("lit again", 1f, up.holesAlpha[0], 0.001f)
        // It waits from there, the arc's head where the ball arrived.
        val waiting = backPose(CLIMB_S)
        assertEquals(-90f, waiting.start + waiting.sweep, 0.001f)
        assertEquals(24f, waiting.sweep, 0.001f)
        assertEquals(waitingPose(1f).sweep, backPose(CLIMB_S + 1f).sweep, 0.001f)
        assertEquals(listOf(1f, 1f, 1f), backPose(CLIMB_S + 1f).holesAlpha)
    }

    private fun List<Float>.rounded() = map { Math.round(it * 1000) / 1000f }
}
