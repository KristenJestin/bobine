package org.bobine.app

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow

// The mark's poses around a wait (#346), as the maintainer's prototype (`mix.html`) moves them: the
// end of a progress, the holes lit at each third, the server lost and its way back. Plain functions
// of the seconds and the state; the screens read them in the drawing, the player too (#345).

/**
 * The end, [seconds] after the progress was whole: the arc full, the three holes jumping once and
 * the ball with them, in [END_S].
 */
internal fun endPose(seconds: Float): ReelPose {
    val jump = bell(seconds / END_S)
    val size = 1f + 0.45f * jump
    return ReelPose(sweep = 360f, ballSize = 1f + 0.25f * jump, holes = listOf(size, size, size))
}

/** Whether [endPose] is over at [seconds]: the mark is whole and still from then on. */
internal fun ended(seconds: Float): Boolean = seconds >= END_S

/**
 * A known [progress] at [seconds]: [progressPose], each hole lit as its third is reached (dim
 * before, 0.22) and swelling by half as it lights.
 */
internal fun fillingPose(seconds: Float, progress: Float): ReelPose {
    val pose = progressPose(seconds, progress.coerceIn(0f, 1f))
    val pops = pops(progress)
    return pose.copy(holes = pose.holes.mapIndexed { i, size -> size * pops[i] }, holesAlpha = lit(progress))
}

/** [fillingPose] still, the phone's animations off: the arc and the holes lit, nothing turned. */
internal fun filledPose(progress: Float): ReelPose =
    ReelPose(sweep = 360f * progress.coerceIn(0f, 1f), holesAlpha = lit(progress))

/** Each hole's opacity at [progress]: dim (0.22) until its third, lit just after it. */
internal fun lit(progress: Float): List<Float> =
    (1..3).map { DIM + (1 - DIM) * out(seg(progress, it / 3f - 0.02f, it / 3f + 0.06f)) }

/** Each hole's size at [progress]: half as big again for a moment as its third is reached. */
private fun pops(progress: Float): List<Float> =
    (1..3).map { 1f + 0.5f * bell(seg(progress, it / 3f - 0.02f, it / 3f + 0.16f)) }

/**
 * The server lost, [seconds] after: the arc, [sweep] long from the top, empties in 0.45 s; the ball
 * leaves its head for the bottom in 0.25 s and swings there like a pendulum, less and less, still
 * from [LOST_STILL_S]; the holes dimmed (0.25), still.
 */
internal fun lostPose(seconds: Float, sweep: Float = MARK_ARC): ReelPose {
    val head = -90f + sweep
    val x = (seconds - 0.15f).coerceAtLeast(0f)
    val swing = if (seconds >= LOST_STILL_S) 90f else 90f + (72f - 90f) * exp(-x * 1.3f) * cos(x * 6f) * 2.6f
    return ReelPose(
        sweep = sweep * (1 - inOut(seg(seconds, 0f, 0.45f))),
        ball = mix(head, swing, seg(seconds, 0f, 0.25f)),
        holesAlpha = listOf(LOST, LOST, LOST),
    )
}

/** Whether [lostPose] is still at [seconds]: nothing moves from then on. */
internal fun settled(seconds: Float): Boolean = seconds >= LOST_STILL_S

/**
 * The way back, [seconds] after Try again: the ball climbs from the bottom to the top in
 * [CLIMB_S], the holes lighting again; then it waits ([waitingPose]), its arc's head where the
 * ball arrived.
 */
internal fun backPose(seconds: Float): ReelPose {
    if (seconds >= CLIMB_S) {
        val waiting = waitingPose(seconds - CLIMB_S)
        return waiting.copy(start = waiting.start - WAIT_FIRST)
    }
    val x = seconds / CLIMB_S
    val alpha = LOST + (1 - LOST) * x
    return ReelPose(sweep = 0f, ball = mix(90f, -90f, inOut(x)), holesAlpha = listOf(alpha, alpha, alpha))
}

/** The end's jump, in seconds. */
internal const val END_S = 0.35f

/** From then on, in seconds, the ball of a lost server hangs still. */
internal const val LOST_STILL_S = 3.5f

/** The ball's climb back, in seconds. */
internal const val CLIMB_S = 0.5f

/** A hole not lit yet, and a lost server's holes. */
private const val DIM = 0.22f
private const val LOST = 0.25f

/** The waiting arc's length as it starts, in degrees ([waitingPose] at 0). */
private const val WAIT_FIRST = 24f

private fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)

private fun mix(a: Float, b: Float, x: Float): Float = a + (b - a) * x

private fun out(x: Float): Float = 1 - (1 - x).pow(3)

private fun inOut(x: Float): Float = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2

private fun bell(x: Float): Float = kotlin.math.sin(Math.PI.toFloat() * x.coerceIn(0f, 1f))
