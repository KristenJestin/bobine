package org.bobine.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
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

/** Where the Home's pull to refresh is: the finger on it, waiting for the Home, its end, going up with the page. */
internal enum class PullPhase { Pulling, Waiting, Ending, Leaving }

/**
 * The pull's mark, [fraction] the pull (1: letting go refreshes), at [seconds] (none: still).
 * Pulled, the finger winds it: the arc and the holes follow, it shows as it comes, whole at 1.
 * Then it waits, ends (the arc full, the holes jumping once) and goes up whole with the page.
 */
internal fun pullPose(fraction: Float, phase: PullPhase, seconds: Float?): ReelPose {
    val pulled = fraction.coerceIn(0f, 1f)
    return when (phase) {
        PullPhase.Pulling -> ReelPose(
            sweep = 360f * pulled,
            holesTurn = -240f * pulled,
            holes = listOf(pulled, pulled, pulled),
            alpha = ((pulled - 0.1f) / 0.4f).coerceIn(0f, 1f),
        )
        PullPhase.Waiting -> seconds?.let(::waitingPose) ?: ReelPose()
        PullPhase.Ending -> seconds?.let(::endPose) ?: ReelPose(sweep = 360f)
        PullPhase.Leaving -> ReelPose(sweep = 360f, alpha = pulled)
    }
}

/** The pull's mark's size, a share of its own: it grows from 0.6 as the finger pulls, whole from then on. */
internal fun pullScale(fraction: Float, phase: PullPhase): Float =
    if (phase == PullPhase.Pulling) 0.6f + 0.4f * fraction.coerceIn(0f, 1f) else 1f

/** The pull's mark at [seconds] since the let go, the Home [answered] then (none: not yet). */
internal fun pullPose(fraction: Float, phase: PullPhase, seconds: Float, answered: Float?, animations: Boolean): ReelPose =
    pullPose(fraction, phase, seconds.takeIf { animations })

/** The pull let go, [seconds] after, the Home [answered] then (none: not yet): it waits, then ends. */
internal fun releasePose(seconds: Float, answered: Float?, animations: Boolean): ReelPose = when {
    !animations -> if (answered == null) ReelPose() else ReelPose(sweep = 360f)
    answered == null || seconds < answered -> waitingPose(seconds)
    else -> endPose(seconds - answered)
}

/** Whether the pull's mark ended at [seconds] since the let go, the Home [answered] then. */
internal fun released(seconds: Float, answered: Float?, animations: Boolean): Boolean =
    answered != null && (!animations || ended(seconds - answered))

/** How far the page is down: Material's pull [fraction], whatever it [held]. */
internal fun pullShown(fraction: Float, held: Float): Float = fraction
