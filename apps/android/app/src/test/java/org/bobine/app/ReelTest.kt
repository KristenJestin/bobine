package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bobine's mark (#343): its poses, plain functions of the time, as the maintainer's mix moves them. */
class ReelTest {
    @Test
    fun at_rest_it_is_the_plain_mark() {
        val pose = ReelPose()
        assertEquals(-90f, pose.start, 0f)
        assertEquals(250f, pose.sweep, 0f)
        assertNull("the ball is the arc's head", pose.ball)
        assertEquals(0f, pose.holesTurn, 0f)
        assertEquals(listOf(1f, 1f, 1f), pose.holes)
    }

    @Test
    fun the_holes_go_round_notch_by_notch() {
        assertEquals(0f, notch(0f).turn, 0.001f)
        assertEquals("a notch is 120 degrees, reached at 55 % of 0.85 s", 120f, notch(0.85f * 0.55f).turn, 0.01f)
        assertTrue("it overshoots on its way", notch(0.85f * 0.385f).turn > 125f)
        assertEquals("held to the next notch", 120f, notch(0.8f).turn, 0.01f)
        assertEquals("the next one starts where it stopped", 120f, notch(0.85f).turn, 0.01f)
        assertEquals(240f, notch(0.85f * 1.55f).turn, 0.01f)
    }

    @Test
    fun the_holes_swell_by_a_quarter_over_the_first_half_of_a_notch() {
        assertEquals(0f, notch(0f).swell, 0.001f)
        assertEquals(1f, notch(0.85f * 0.25f).swell, 0.001f)
        assertEquals(0f, notch(0.85f * 0.5f).swell, 0.001f)
        assertEquals(0f, notch(0.85f * 0.8f).swell, 0.001f)
        assertEquals(listOf(1.25f, 1.25f, 1.25f), progressPose(0.85f * 0.25f, 0.5f).holes.map { Math.round(it * 1000) / 1000f })
    }

    @Test
    fun waiting_the_arc_winds_after_the_ball() {
        val first = waitingPose(0f)
        assertEquals(-90f, first.start, 0.001f)
        assertEquals("at its shortest, 24 degrees", 24f, first.sweep, 0.001f)
        assertNull("the ball at its head", first.ball)
        val half = waitingPose(0.75f)
        assertEquals("at its longest, 274 degrees", 274f, half.sweep, 0.001f)
        assertEquals("70 degrees a second", -90f + 0.75f * 70f, half.start, 0.001f)
        // Smooth from one winding to the next: the tail caught up, the next starts there.
        val end = waitingPose(1.4999f)
        val next = waitingPose(1.5f)
        assertEquals(end.start, next.start, 0.1f)
        assertEquals(end.sweep, next.sweep, 0.1f)
        assertEquals(24f, next.sweep, 0.001f)
        assertEquals("the holes by the notch", notch(1.1f).turn, waitingPose(1.1f).holesTurn, 0.001f)
    }

    @Test
    fun a_known_progress_is_the_arc_from_the_top() {
        val pose = progressPose(0f, 0.43f)
        assertEquals(-90f, pose.start, 0f)
        assertEquals(154.8f, pose.sweep, 0.001f)
        assertEquals(360f, progressPose(3f, 1f).sweep, 0.001f)
        assertEquals("the holes by the notch", notch(3f).turn, progressPose(3f, 1f).holesTurn, 0.001f)
    }
}
