package org.bobine.app

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Home's pull let go (#359): one movement from the finger to the end, a plain function of the
 * seconds since the let go and of when the answer came.
 */
class PullReleaseTest {
    /** Where the finger leaves the mark when letting go refreshes. */
    private val finger = pullPose(1f, PullPhase.Pulling, seconds = 0f, answered = null, animations = true)

    @Test
    fun an_instant_answer_turns_once_whole_then_ends() {
        val unwound = releasePose(0.6f, answered = 0f, animations = true)
        assertTrue("it unwinds first: ${unwound.sweep}", unwound.sweep < 60f)
        assertFalse("it ends before its whole turn", released(1.2f, answered = 0f, animations = true))
        val wound = releasePose(1.2f, answered = 0f, animations = true)
        assertEquals("wound whole again after one turn", 360f, wound.sweep, 0.01f)
        val jumping = releasePose(1.2f + 0.35f / 2, answered = 0f, animations = true)
        assertEquals("then the holes jump", 1.45f, jumping.holes[0], 0.01f)
        assertEquals(360f, jumping.sweep, 0f)
        assertFalse(released(1.54f, answered = 0f, animations = true))
        assertTrue("over once the jump is", released(1.56f, answered = 0f, animations = true))
        assertEquals("an answer at 50 ms ends with it", released(1.54f, 0.05f, true), released(1.54f, 0f, true))
    }

    @Test
    fun an_answer_after_five_seconds_turns_until_then_and_ends_from_where_it_is() {
        val waiting = releasePose(5f, answered = null, animations = true)
        assertEquals("the answer changes nothing at once", waiting, releasePose(5f, answered = 5f, animations = true))
        assertTrue("caught unwinding: ${waiting.sweep}", waiting.sweep < 350f)
        val closing = releasePose(5.15f, answered = 5f, animations = true)
        assertEquals("the arc's tail stays where the answer found it", waiting.start, closing.start, 0.01f)
        assertTrue("its head winds on: ${closing.sweep}", closing.sweep > waiting.sweep && closing.sweep < 360f)
        val closed = releasePose(5.3f, answered = 5f, animations = true)
        assertEquals("whole in 0.3 s", 360f, closed.sweep, 0.01f)
        assertEquals(waiting.start, closed.start, 0.01f)
        assertFalse(released(5.64f, answered = 5f, animations = true))
        assertTrue("then the jump", released(5.66f, answered = 5f, animations = true))
        assertEquals("still from then on", releasePose(5.66f, 5f, true), releasePose(9f, 5f, true))
    }

    @Test
    fun no_pose_between_two_frames_moves_by_more_than_one_frame_allows() {
        // At 60 frames a second the wait's ends move 1750 degrees a second at most (an unwinding,
        // then a winding, of 336 degrees each over 0.6 s, eased three times as fast as their mean
        // at their middle, and the 70 degrees a second it goes round), the arc closes at most 1680
        // (336 degrees, eased 1.5 times as fast as their mean over 0.3 s), the holes turn 1258
        // (a notch's 120 degrees, eased 4.9 times as fast as their mean over 0.47 s), and the
        // end's jump swells them by 0.45 over 0.35 s, a sine: 4.04 a second.
        for (answer in listOf(0f, 0.05f, 0.3f, 0.9f, 5f)) {
            var last = finger
            var frame = 0
            while (frame / 60f < answer + 2.5f) {
                val at = frame / 60f
                val pose = releasePose(at, answer.takeIf { it <= at }, animations = true)
                val what = "answered at ${answer}s, frame $frame"
                assertTrue("$what: the arc's start jumps ${pose.start - last.start}", abs(pose.start - last.start) <= 30f)
                assertTrue("$what: the arc's length jumps ${pose.sweep - last.sweep}", abs(pose.sweep - last.sweep) <= 30f)
                assertTrue("$what: the ball jumps", abs(head(pose) - head(last)) <= 30f)
                assertTrue("$what: the holes turn by ${pose.holesTurn - last.holesTurn}", abs(pose.holesTurn - last.holesTurn) <= 22f)
                pose.holes.indices.forEach { assertTrue("$what: a hole swells by ${pose.holes[it] - last.holes[it]}", abs(pose.holes[it] - last.holes[it]) <= 0.07f) }
                assertTrue("$what: the ball swells", abs(pose.ballSize - last.ballSize) <= 0.04f)
                assertEquals("$what: the mark fades", 1f, pose.alpha, 0f)
                last = pose
                frame++
            }
            assertTrue("answered at ${answer}s: it never ends", released(frame / 60f, answer, animations = true))
            assertEquals("answered at ${answer}s: whole at its end", 360f, last.sweep, 0.01f)
        }
    }

    @Test
    fun a_second_pull_during_the_end_takes_the_mark_back() {
        // The page stays down under the mark while it ends, with Material's own pull already back
        // to nothing: free for the finger, which takes the page past it.
        assertEquals("the page stays down", 1f, pullShown(fraction = 0f, held = 1f), 0f)
        assertEquals("the finger takes it further", 1.3f, pullShown(fraction = 1.3f, held = 1f), 0f)
        assertEquals("then goes up with it", 0.4f, pullShown(fraction = 0f, held = 0.4f), 0f)
        assertEquals("the finger alone", 0.6f, pullShown(fraction = 0.6f, held = 0f), 0f)
        // Let go again: the mark starts again from where the finger leaves it.
        val again = releasePose(0f, answered = null, animations = true)
        assertEquals(finger.sweep, again.sweep, 0.001f)
        assertEquals(finger.start, again.start, 0.001f)
        assertEquals(finger.holesTurn, again.holesTurn, 0.001f)
    }

    @Test
    fun with_the_animations_off_no_turn_and_no_delay() {
        val waiting = releasePose(0f, answered = null, animations = false)
        assertEquals("whole where the finger left it", 360f, waiting.sweep, 0f)
        assertEquals("nothing turned", 0f, waiting.holesTurn, 0f)
        assertEquals(waiting, releasePose(0f, answered = 0f, animations = false))
        assertFalse(released(0f, answered = null, animations = false))
        assertTrue("over as the answer comes", released(0f, answered = 0f, animations = false))
    }

    /** Where the ball is: the arc's head, unless the pose puts it elsewhere. */
    private fun head(pose: ReelPose) = pose.ball ?: (pose.start + pose.sweep)
}
