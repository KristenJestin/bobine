package org.bobine.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// Bobine's mark, drawn (#343): the start's logo (#313), the update's strip, and what waits or
// fills elsewhere draw it alike. The movement is the maintainer's chosen mix (prototype `mix.html`):
// the arc winds after the ball, the holes go round notch by notch.

/**
 * The mark at one moment. Angles in degrees, clockwise from the right (the top is -90): the red
 * arc from [start], [sweep] long; the ball at [ball] (none: the arc's head), [ballSize] its size;
 * the holes turned by [holesTurn] round the middle, each its size and opacity; the brown ring's
 * opacity, and the whole mark's.
 */
internal data class ReelPose(
    val start: Float = -90f,
    val sweep: Float = MARK_ARC,
    val ball: Float? = null,
    val ballSize: Float = 1f,
    val holesTurn: Float = 0f,
    val holes: List<Float> = WHOLE,
    val holesAlpha: List<Float> = WHOLE,
    val ring: Float = 1f,
    val alpha: Float = 1f,
)

/**
 * The mark in a square of [size] (the ball's top to the ring's bottom), as [pose] says: read in
 * the drawing, so that a new pose redraws the mark and composes nothing. A screen reader is told
 * nothing of it.
 */
@Composable
internal fun Reel(pose: () -> ReelPose, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        drawReel(pose(), center, this.size.minDimension / REEL_BOX)
    }
}

/** The mark's drawing (200 units, its middle at 100,100) as [pose] says, its middle at [middle], [unit] pixels a unit. */
internal fun DrawScope.drawReel(pose: ReelPose, middle: Offset, unit: Float) {
    withTransform({
        translate(middle.x, middle.y)
        scale(unit, unit, pivot = Offset.Zero)
        translate(-100f, -100f)
    }) {
        val centre = Offset(100f, 100f)
        drawCircle(Brown, radius = 72f, center = centre, alpha = pose.ring * pose.alpha, style = Stroke(28f))
        if (pose.sweep > 1f) {
            drawArc(
                Red,
                startAngle = pose.start,
                sweepAngle = min(pose.sweep, 360f),
                useCenter = false,
                topLeft = Offset(28f, 28f),
                size = Size(144f, 144f),
                alpha = pose.alpha,
                style = Stroke(28f, cap = StrokeCap.Round),
            )
        }
        val at = Math.toRadians((pose.ball ?: (pose.start + pose.sweep)).toDouble())
        val ball = Offset(100f + 72f * cos(at).toFloat(), 100f + 72f * sin(at).toFloat())
        drawCircle(Cream, radius = 22f * pose.ballSize.coerceAtLeast(0f), center = ball, alpha = pose.alpha)
        rotate(pose.holesTurn, pivot = centre) {
            HOLES.forEachIndexed { i, hole ->
                drawCircle(Cream, radius = 14f * pose.holes[i].coerceAtLeast(0f), center = hole, alpha = pose.alpha * pose.holesAlpha[i])
            }
        }
    }
}

/** The holes at [seconds]: how far they turned, in degrees, and how much they swell, 0 to 1. */
internal data class Notch(val turn: Float, val swell: Float)

/**
 * One notch each 0.85 s: 120 degrees, eased with a back overshoot over the first 55 % of it, the
 * holes swelling by a quarter at most over its first half.
 */
internal fun notch(seconds: Float): Notch {
    val n = floor(seconds / NOTCH_S)
    val x = seconds / NOTCH_S - n
    return Notch(120f * (n + back(clamp(x / 0.55f))), bell(x / 0.5f))
}

/**
 * Waiting with no known progress: the arc's head and tail each eased over half of 1.5 s, the arc
 * 24 to 274 degrees long and going round 70 degrees a second, the ball at its head; the holes by
 * [notch].
 */
internal fun waitingPose(seconds: Float): ReelPose {
    val n = floor(seconds / WIND_S)
    val x = seconds / WIND_S - n
    val head = inOut(clamp(x * 2))
    val tail = inOut(clamp(x * 2 - 1))
    return notched(seconds, ReelPose(start = -90f + seconds * 70f + 250f * (n + tail), sweep = 24f + 250f * (head - tail)))
}

/** A known [progress], 0 to 1: the arc from the top, the ball at its head; the holes by [notch]. */
internal fun progressPose(seconds: Float, progress: Float): ReelPose =
    notched(seconds, ReelPose(sweep = 360f * progress))

private fun notched(seconds: Float, pose: ReelPose): ReelPose {
    val (turn, swell) = notch(seconds)
    val size = 1f + 0.25f * swell
    return pose.copy(holesTurn = turn, holes = listOf(size, size, size))
}

/** The mark's arc as it is drawn at rest, in degrees. */
internal const val MARK_ARC = 250f

/** A notch of the holes, and a winding of the arc, in seconds. */
private const val NOTCH_S = 0.85f
private const val WIND_S = 1.5f

/** The square the mark fills, in units of its drawing: the ball's top (6) to the ring's bottom (186), 4 to 196. */
private const val REEL_BOX = 192f

private val Brown = Color(0xFF502F16)
private val Red = Color(0xFFF45246)
private val HOLES = listOf(Offset(100f, 74f), Offset(122.5f, 113f), Offset(77.5f, 113f))
private val WHOLE = listOf(1f, 1f, 1f)

private fun clamp(x: Float): Float = x.coerceIn(0f, 1f)

private fun inOut(x: Float): Float = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2

/** Ease-out-back, overshooting by 1.9. */
private fun back(x: Float): Float {
    val c = 1.9f
    return 1 + (c + 1) * (x - 1).pow(3) + c * (x - 1).pow(2)
}

private fun bell(x: Float): Float = sin(PI.toFloat() * clamp(x))
