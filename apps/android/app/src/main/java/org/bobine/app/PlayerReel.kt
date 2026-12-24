package org.bobine.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// The player's mark (#345): a film opening, a film waiting for the network, the next episode.
// Plain functions of the seconds and the state, as the maintainer's prototype (`mix.html`) moves
// them; the player's screen reads them in the drawing.

/** How long a film opens, or waits for the network, before the mark shows: one ready sooner shows none. */
internal const val MARK_AFTER_MS = 400L

/** The opening's three steps: the server gave the playback, the file is loaded, the first picture is ready. */
internal const val OPENING_STEPS = 3

/**
 * The opening's progress at [seconds], 0 to 1, with [done] the second each step was done (none:
 * not yet): a third for each step done, and between two steps a creep of 0.09 a second, at most 60 %
 * of the way to the next, so it never looks stuck and never lies about a step.
 */
internal fun openingProgress(seconds: Float, done: List<Float?>): Float {
    var progress = min(CREEP, max(0f, seconds) * CREEP_RATE)
    done.forEachIndexed { i, at ->
        if (at != null && seconds >= at) {
            progress = (i + 1f) / OPENING_STEPS + if (i < OPENING_STEPS - 1) min(CREEP, (seconds - at) * CREEP_RATE) else 0f
        }
    }
    return progress
}

/** [openingProgress] smoothed over its last 0.36 s, never before the screen opened: a step comes in a glide, not a jump. */
internal fun smoothOpening(seconds: Float, done: List<Float?>): Float =
    (0 until SMOOTH_SAMPLES).map { openingProgress(max(0f, seconds - it * SMOOTH_STEP), done) }.average().toFloat()

/** The mark while the film opens, at [seconds]: the arc the steps' progress, each step done a hole lit. */
internal fun openingPose(seconds: Float, done: List<Float?>): ReelPose = fillingPose(seconds, smoothOpening(seconds, done))

/** [openingPose] still, the phone's animations off: a third of the arc and a hole lit for each of the [steps] done. */
internal fun openingStill(steps: Int): ReelPose =
    ReelPose(sweep = 360f * steps / OPENING_STEPS, holesAlpha = lit(steps.toFloat() / OPENING_STEPS + LIT_PAST))

/**
 * The opening's end at [seconds] of the mark, [sinceReady] after the first picture was ready: the
 * arc fills, the holes, the ball and the title go, then the ring grows out of the screen with the film
 * showing through it ([open], 0 to 1, over 600 ms).
 */
internal data class OpeningEnd(val pose: ReelPose, val open: Float, val words: Float)

internal fun openingEnd(seconds: Float, sinceReady: Float, done: List<Float?>): OpeningEnd {
    val progress = smoothOpening(seconds, done)
    val filling = fillingPose(seconds, progress)
    val going = 1f - seg(sinceReady, 0.1f, 0.3f)
    val pose = filling.copy(
        sweep = 360f * max(progress, seg(sinceReady, 0f, 0.15f)),
        ballSize = going,
        holes = filling.holes.map { it * going },
    )
    return OpeningEnd(pose, open = inOut(seg(sinceReady, CIRCLE_FROM_S, OPENING_END_S)), words = going)
}

/** The opening's end is over [OPENING_END_S] after the picture was ready: the film shows whole. */
internal const val OPENING_END_S = 0.85f

/** The circle starts opening this long after the picture was ready. */
private const val CIRCLE_FROM_S = 0.25f

/** The mark's half size at [open]: it grows with the circle, its ring going out of the screen. */
internal fun openingMarkRadius(open: Float, mark: Float, reach: Float): Float = mix(mark, reach / HOLE_SHARE, open)

/** The inside of the ring, as a share of the mark's half size: 58 of its 96 units. */
internal const val HOLE_SHARE = 58f / 96f

/**
 * A film waiting for the network: mpv's wait (`paused-for-cache`) and the cache's filling
 * (`cache-buffering-state`), never going back within one wait.
 */
internal class NetworkWait {
    var waiting = false
        private set

    /** The cache's filling, 0 to 1: the most it reached in this wait. */
    var filling = 0f
        private set

    fun see(buffering: Boolean, percent: Long) {
        if (buffering && !waiting) filling = 0f
        waiting = buffering
        if (buffering) filling = max(filling, (percent / 100f).coerceIn(0f, 1f))
    }
}

/** Whether a network wait of [waitedMs] shows the mark: a shorter one, a seek's, shows nothing. */
internal fun waitShows(waitedMs: Long): Boolean = waitedMs >= MARK_AFTER_MS

/**
 * The mark of a network wait at [seconds]: its arc the cache's [filling]; [goneFor] seconds after
 * the film went on, the holes jump once ([endPose]) and it fades.
 */
internal fun networkPose(seconds: Float, filling: Float, goneFor: Float?): ReelPose =
    if (goneFor == null) progressPose(seconds, filling.coerceIn(0f, 1f)) else endPose(goneFor).copy(alpha = networkGoing(goneFor))

/** [networkPose] still, the phone's animations off: the arc the filling, nothing turned. */
internal fun networkStill(filling: Float): ReelPose = ReelPose(sweep = 360f * filling.coerceIn(0f, 1f))

/** The network wait's opacity, [goneFor] seconds after the film went on: whole through the holes' jump, gone at [NETWORK_GONE_S]. */
internal fun networkGoing(goneFor: Float): Float = 1f - seg(goneFor, 0.4f, NETWORK_GONE_S)

/** The network wait's mark fades in over this, in seconds, after it comes. */
internal fun networkComing(shownFor: Float): Float = seg(shownFor, 0f, 0.25f)

/** The network wait is gone this long after the film went on, in seconds. */
internal const val NETWORK_GONE_S = 0.65f

/** How much the picture darkens while it waits for the network. */
internal const val NETWORK_DIM = 0.5f

/**
 * The next episode's count, [left] of it still to go (1 to 0): the arc full at first and emptying, a
 * hole going out at each third, the holes turned back with it unless [still].
 */
internal fun countdownPose(left: Float, still: Boolean = false): ReelPose {
    val share = left.coerceIn(0f, 1f)
    return ReelPose(
        sweep = 360f * share,
        holesTurn = if (still) 0f else -360f * (1 - share),
        holesAlpha = (0 until 3).map { DIM + (1 - DIM) * seg(share, it / 3f, it / 3f + 0.05f) },
    )
}

/** What the arc creeps a second between two steps, and the most it creeps: 60 % of a third. */
private const val CREEP_RATE = 0.09f
private const val CREEP = 0.2f

/** The samples [smoothOpening] averages, and how far apart, in seconds. */
private const val SMOOTH_SAMPLES = 12
private const val SMOOTH_STEP = 0.03f

/** Past a third, how far a still hole is taken as reached: lit whole. */
private const val LIT_PAST = 0.06f

/** A hole gone out. */
private const val DIM = 0.22f

private fun seg(t: Float, a: Float, b: Float): Float = ((t - a) / (b - a)).coerceIn(0f, 1f)

private fun mix(a: Float, b: Float, x: Float): Float = a + (b - a) * x

private fun inOut(x: Float): Float = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2
