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
internal fun downloadPose(state: DownloadState, progress: Float, seconds: Float?): ReelPose = ReelPose()

/** What a title's download shows before its word. */
internal enum class DownloadShows { ARROW, MARK, ON_PHONE }

/** What a title's download shows in [state]: the mark while it comes, and while its end jumps ([ending]). */
internal fun downloadShows(state: DownloadState?, ending: Boolean): DownloadShows = DownloadShows.ARROW

/**
 * Whether a download's mark moves: only the one downloading now, never while the server cannot be
 * reached ([offline]: nothing comes), and only with the phone's [animations] on.
 */
internal fun downloadMoves(state: DownloadState?, offline: Boolean, animations: Boolean): Boolean = false

/**
 * The mark of a page with no server, at [seconds] (none: still): it waits while the server is
 * [asking]ed, the ball climbing back first when it was lost before ([back]); lost, it empties
 * and swings, then hangs still.
 */
internal fun unreachablePose(asking: Boolean, back: Boolean, seconds: Float?): ReelPose = ReelPose()

/** How long the mark of a page with no server moves, in seconds: lost, until the ball hangs still. */
internal fun unreachableMoves(asking: Boolean): Float = 0f

/** Where the Home's pull to refresh is: the finger on it, waiting for the Home, its end, going up with the page. */
internal enum class PullPhase { Pulling, Waiting, Ending, Leaving }

/**
 * The pull's mark, [fraction] the pull (1: letting go refreshes), at [seconds] (none: still).
 * Pulled, the finger winds it: the arc and the holes follow, it shows as it comes, whole at 1.
 * Then it waits, ends (the arc full, the holes jumping once) and goes up whole with the page.
 */
internal fun pullPose(fraction: Float, phase: PullPhase, seconds: Float?): ReelPose = ReelPose()

/** The pull's mark's size, a share of its own: it grows from 0.6 as the finger pulls, whole from then on. */
internal fun pullScale(fraction: Float, phase: PullPhase): Float = 0f
