package org.bobine.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import org.bobine.core.DownloadState

// Where the pages show the mark (#346): the choice of its pose is a plain function of the state and
// of the seconds it moved, none when it is still (the phone's animations off, or nothing moving).

/**
 * The seconds the mark has moved since [key] last changed, ticking at each frame while [moving],
 * up to [until]; 0 when still. Read it in the drawing only: a frame redraws, it composes nothing.
 */
@Composable
internal fun reelSeconds(moving: Boolean, key: Any? = null, until: Float = Float.POSITIVE_INFINITY): FloatState {
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving, key) {
        clock.floatValue = 0f
        if (moving) {
            val first = withFrameNanos { it }
            while (clock.floatValue < until) withFrameNanos { clock.floatValue = (it - first) / 1e9f }
        }
    }
    return clock
}

/**
 * A download's mark, a title's or a row's of the Downloads page, at [seconds] (none: still): its
 * arc the progress, a hole lit at each third; the holes go round only while it downloads.
 */
internal fun downloadPose(state: DownloadState, progress: Float, seconds: Float?): ReelPose =
    if (state == DownloadState.Downloading && seconds != null) fillingPose(seconds, progress) else filledPose(progress)

/** What a title's download shows before its word. */
internal enum class DownloadShows { ARROW, MARK, ON_PHONE }

/** What a title's download shows in [state]: the mark while it comes, and while its end jumps ([ending]). */
internal fun downloadShows(state: DownloadState?, ending: Boolean): DownloadShows = when {
    ending -> DownloadShows.MARK
    state == DownloadState.Queued || state == DownloadState.Downloading -> DownloadShows.MARK
    state == DownloadState.Done -> DownloadShows.ON_PHONE
    else -> DownloadShows.ARROW
}

/**
 * Whether a download's mark moves: only the one downloading now, never while the server cannot be
 * reached ([offline]: nothing comes), and only with the phone's [animations] on.
 */
internal fun downloadMoves(state: DownloadState?, offline: Boolean, animations: Boolean): Boolean =
    animations && !offline && state == DownloadState.Downloading

/**
 * The mark of a page with no server, at [seconds] (none: still): it waits while the server is
 * [asking]ed, the ball climbing back first when it was lost before ([back]); lost, it empties
 * and swings, then hangs still.
 */
internal fun unreachablePose(asking: Boolean, back: Boolean, seconds: Float?): ReelPose = when {
    asking && seconds == null -> ReelPose()
    asking && back -> backPose(seconds!!)
    asking -> waitingPose(seconds!!)
    else -> lostPose(seconds ?: LOST_STILL_S)
}

/** How long the mark of a page with no server moves, in seconds: lost, until the ball hangs still. */
internal fun unreachableMoves(asking: Boolean): Float = if (asking) Float.POSITIVE_INFINITY else LOST_STILL_S

/** Where the Home's pull to refresh is: the finger on it, let go (waiting for the Home, then ending), going up with the page. */
internal enum class PullPhase { Pulling, Releasing, Leaving }

/**
 * The pull's mark, [fraction] the pull (1: letting go refreshes), [seconds] after the let go, the
 * Home [answered] then (none: not yet). Pulled, the finger winds it: the arc and the holes follow,
 * it shows as it comes, whole at 1. Let go, it goes on from there ([releasePose]), then goes up
 * whole with the page.
 */
internal fun pullPose(fraction: Float, phase: PullPhase, seconds: Float, answered: Float?, animations: Boolean): ReelPose {
    val pulled = fraction.coerceIn(0f, 1f)
    return when (phase) {
        PullPhase.Pulling -> ReelPose(
            sweep = 360f * pulled,
            holesTurn = -240f * pulled,
            holes = listOf(pulled, pulled, pulled),
            alpha = ((pulled - 0.1f) / 0.4f).coerceIn(0f, 1f),
        )
        PullPhase.Releasing -> releasePose(seconds, answered, animations)
        PullPhase.Leaving -> releasePose(seconds, answered, animations).copy(alpha = pulled)
    }
}

/**
 * The pull let go, [seconds] after, the Home [answered] then (none: not yet), in one movement from
 * where the finger left it: the whole arc unwinds and winds again, as long as the Home is asked and
 * at least once ([PULL_WIND_S]); then it closes whole from where it is in [PULL_CLOSE_S], its tail
 * still, and the holes jump ([endPose]). With the phone's animations off, the whole arc, still.
 */
internal fun releasePose(seconds: Float, answered: Float?, animations: Boolean): ReelPose {
    if (!animations) return ReelPose(sweep = 360f)
    val at = seconds.coerceAtLeast(0f)
    val from = answered?.let(::closing)
    if (from == null || at <= from) return unwinding(at)
    val left = unwinding(from)
    if (at < from + PULL_CLOSE_S) {
        val close = smooth((at - from) / PULL_CLOSE_S)
        return left.copy(sweep = left.sweep + (360f - left.sweep) * close, holes = left.holes.map { 1f + (it - 1f) * (1 - close) })
    }
    return endPose(at - from - PULL_CLOSE_S).copy(start = left.start, holesTurn = left.holesTurn)
}

/** Whether the pull's mark is over at [seconds] since the let go, the Home [answered] then: whole and still from then on. */
internal fun released(seconds: Float, answered: Float?, animations: Boolean): Boolean =
    answered != null && (!animations || seconds >= closing(answered) + PULL_CLOSE_S + END_S)

/** How far the page is down, a share of the pull: Material's own [fraction], or further while the page is [held] under the mark. */
internal fun pullShown(fraction: Float, held: Float): Float = max(fraction, held)

/** When the arc starts closing, the Home [answered] that long after the let go: then, but not before its first wind closes. */
private fun closing(answered: Float): Float = max(answered, PULL_WIND_S - PULL_CLOSE_S)

/**
 * The pull's wait: the whole arc's tail eased round to its head, then the head away from it, each
 * over half of [PULL_WIND_S], the arc 24 to 360 degrees long and going round 70 degrees a second,
 * the ball at its head; the holes by [notch], from where the finger turned them.
 */
private fun unwinding(seconds: Float): ReelPose {
    val n = floor(seconds / PULL_WIND_S)
    val x = seconds / PULL_WIND_S - n
    val tail = inOut((x * 2).coerceIn(0f, 1f))
    val head = inOut((x * 2 - 1).coerceIn(0f, 1f))
    val (turn, swell) = notch(seconds)
    val size = 1f + 0.25f * swell
    return ReelPose(
        start = -90f + seconds * 70f + UNWOUND * (n + tail),
        sweep = 360f - UNWOUND * (tail - head),
        holesTurn = -240f + turn,
        holes = listOf(size, size, size),
    )
}

/**
 * The pull's arc unwound and wound again, in seconds: the least it turns before its end. 1.2 s, the
 * longest of "about a second", as its ends go round 336 degrees each way, a third more than the
 * other waits' 250 in 1.5 s: at their fastest 1750 degrees a second, 2300 at 0.9 s.
 */
internal const val PULL_WIND_S = 1.2f

/** The pull's arc closing whole from where the answer found it, in seconds, before the holes jump. */
internal const val PULL_CLOSE_S = 0.3f

/** How far the pull's arc unwinds from whole, in degrees: down to 24, the other waits' shortest. */
private const val UNWOUND = 336f

private fun inOut(x: Float): Float = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2

private fun smooth(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/** The pull's mark's size, a share of its own: it grows from 0.6 as the finger pulls, whole from then on. */
internal fun pullScale(fraction: Float, phase: PullPhase): Float =
    if (phase == PullPhase.Pulling) 0.6f + 0.4f * fraction.coerceIn(0f, 1f) else 1f

