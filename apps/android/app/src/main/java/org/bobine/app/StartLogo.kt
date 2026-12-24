package org.bobine.app

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// The logo drawing itself at a start from the icon, then taking its place on the page (#313).
// The timeline is version B of the prototype the maintainer chose, in milliseconds.

/** When the logo plays, and the switch the emulator's tests turn. */
internal object StartLogo {
    /**
     * Whether the phone's animations are on. The emulator's tests set it ([EmulatorTest]: off), so
     * that only the logo's own tests play it.
     */
    @Volatile
    var animations: () -> Boolean = { ValueAnimator.areAnimatorsEnabled() }

    /**
     * A start from the icon only ([launcher]: the launcher's intent), not an activity the system
     * [rebuilt], a notification [tapped], a [film] given, nor with the phone's animations off.
     */
    fun plays(rebuilt: Boolean, launcher: Boolean, tapped: Boolean, film: Boolean, animations: Boolean): Boolean =
        launcher && !rebuilt && !tapped && !film && animations
}

/** Where the mark's middle is and how big, in pixels: [unit] pixels per unit of its drawing. */
internal data class LogoPlace(val x: Float, val y: Float, val unit: Float) {
    companion object {
        /**
         * The place of the drawable `mark` drawn in a square of [size] pixels at [left], [top]: its
         * drawing (200 units, its middle at 100,100) is scaled by 0.8434 and moved by 3.1,-4.3 in
         * a viewport of 160.
         */
        fun of(left: Float, top: Float, size: Float): LogoPlace = LogoPlace(
            x = left + size * MARK_MIDDLE_X / MARK_VIEWPORT,
            y = top + size * MARK_MIDDLE_Y / MARK_VIEWPORT,
            unit = size * MARK_SCALE / MARK_VIEWPORT,
        )
    }
}

/** The logo at one moment: its drawing, then where it is and how much of the ground still covers the page. */
internal data class LogoFrame(
    /** The red arc, in degrees: 0 to 250. */
    val sweep: Float,
    /** The whole mark turned, in degrees: upright at 0. */
    val turn: Float,
    /** The ball's size, 1 its own (more while it overshoots). */
    val ball: Float,
    /** The brown ring's opacity. */
    val ring: Float,
    /** Each hole's size, 1 its own. */
    val holes: List<Float>,
    val place: LogoPlace,
    /** The whole mark's opacity. */
    val alpha: Float,
    /** The ground's opacity over the page. */
    val ground: Float,
)

/**
 * The logo at [ms] after its first frame, on a screen of [width] by [height] pixels, landing on
 * [target], the page's own mark, or fading with the ground when there is none.
 */
internal fun logoFrame(ms: Float, width: Float, height: Float, target: LogoPlace?): LogoFrame {
    val pop = outCubic(part(ms, 0f, 160f))
    val middle = LogoPlace(width / 2, height / 2, MIDDLE_SHARE * min(width, height) / RING_WIDTH)
    val flight = inOutCubic(part(ms, FLIGHT_STARTS, 1240f))
    val ground = 1 - inOutCubic(part(ms, 860f, 1220f))
    val place = if (target != null) {
        LogoPlace(mix(middle.x, target.x, flight), mix(middle.y, target.y, flight), mix(middle.unit, target.unit, flight))
    } else {
        middle.copy(unit = middle.unit * mix(1f, FADE_GROWS, flight))
    }
    return LogoFrame(
        sweep = ARC * inOutCubic(part(ms, 40f, 620f)),
        turn = mix(-400f, 0f, outCubic(part(ms, 0f, 720f))),
        ball = outBack(pop),
        ring = pop,
        holes = List(3) { i -> outBack(part(ms, 300f + 80 * i, 520f + 80 * i)) },
        place = place,
        alpha = if (target != null) 1f else ground,
        ground = ground,
    )
}

/** The logo playing: how far it is, and the page's mark it lands on. */
internal class StartLogoState {
    /** Milliseconds since its first frame. */
    var ms by mutableFloatStateOf(0f)

    /** Over: skipped or ended; the page's mark shows. */
    var over by mutableStateOf(false)

    /** The page's mark, where it is now; null while there is none. */
    var target by mutableStateOf<LogoPlace?>(null)

    /** Where it lands, chosen when it starts to fly: null fades with the ground. */
    var landing by mutableStateOf<LogoPlace?>(null)

    /** Whether it started to fly, the landing chosen. */
    var flying by mutableStateOf(false)

    /**
     * Whether the page's mark shows: once the logo is over, or as soon as it fades with no mark to
     * land on, so that a mark that comes after shows with its page.
     */
    val markShown: Boolean get() = over || (flying && landing == null)
}

/** The logo of this start, given to the pages' marks: none when it does not play. */
internal val LocalStartLogo = compositionLocalOf<StartLogoState?> { null }

/**
 * The page's own mark, where the logo lands: hidden while the logo plays, so there are never two,
 * and its place told to it, measured where it really is.
 */
internal fun Modifier.landingMark(): Modifier = composed {
    val logo = LocalStartLogo.current
    if (logo == null) {
        this
    } else {
        // Gone, it is no longer a place to land; the logo already flying keeps the last one.
        DisposableEffect(logo) { onDispose { logo.target = null } }
        this
            .onGloballyPositioned { coordinates ->
                val bounds = coordinates.boundsInRoot()
                logo.target = if (bounds.isEmpty) null else LogoPlace.of(bounds.left, bounds.top, bounds.width)
            }
            .graphicsLayer { alpha = if (logo.markShown) 1f else 0f }
    }
}

/**
 * The logo over the page loading under it: it never waits for anything. A tap anywhere skips it
 * at once to the page, and that tap opens nothing under it (Back skips it too: `App`). A screen
 * reader is told nothing of it.
 */
@Composable
internal fun StartLogoOver(logo: StartLogoState) {
    LaunchedEffect(logo) {
        val first = withFrameMillis { it }
        while (!logo.over) {
            val ms = (withFrameMillis { it } - first).toFloat()
            if (!logo.flying && ms >= FLIGHT_STARTS) {
                logo.flying = true
                logo.landing = logo.target
            }
            // Flying, it follows the page's mark where it is now, the last place it had once gone.
            if (logo.flying && logo.landing != null) logo.target?.let { logo.landing = it }
            logo.ms = ms
            if (ms >= LOGO_ENDS) logo.over = true
        }
    }
    Canvas(
        Modifier
            .fillMaxSize()
            .testTag("start-logo")
            .pointerInput(logo) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                        logo.over = true
                    }
                }
            },
    ) {
        // Read here, in the drawing: a frame redraws the logo, and composes nothing.
        val frame = logoFrame(logo.ms, size.width, size.height, logo.landing)
        drawRect(Ink, alpha = frame.ground)
        drawLogo(frame)
    }
}

private fun DrawScope.drawLogo(frame: LogoFrame) {
    val place = frame.place
    withTransform({
        translate(place.x, place.y)
        scale(place.unit, place.unit, pivot = Offset.Zero)
        rotate(frame.turn, pivot = Offset.Zero)
        translate(-100f, -100f)
    }) {
        val middle = Offset(100f, 100f)
        drawCircle(Brown, radius = 72f, center = middle, alpha = frame.ring * frame.alpha, style = Stroke(28f))
        if (frame.sweep > 1f) {
            drawArc(
                Red,
                startAngle = -90f,
                sweepAngle = frame.sweep,
                useCenter = false,
                topLeft = Offset(28f, 28f),
                size = Size(144f, 144f),
                alpha = frame.alpha,
                style = Stroke(28f, cap = StrokeCap.Round),
            )
        }
        // The ball at the arc's tip.
        val tip = Math.toRadians((frame.sweep - 90f).toDouble())
        val ball = Offset(100f + 72f * cos(tip).toFloat(), 100f + 72f * sin(tip).toFloat())
        drawCircle(Cream, radius = 22f * frame.ball.coerceAtLeast(0f), center = ball, alpha = frame.alpha)
        HOLES.forEachIndexed { i, hole ->
            drawCircle(Cream, radius = 14f * frame.holes[i].coerceAtLeast(0f), center = hole, alpha = frame.alpha)
        }
    }
}

/** When the logo ends: the page's mark shows, the logo is gone. */
internal const val LOGO_ENDS = 1300f

/** When it starts to fly to the page's mark, the landing chosen then. */
private const val FLIGHT_STARTS = 760f

/** The arc's whole sweep, in degrees. */
private const val ARC = 250f

/** The ring's outer width in units of the drawing (72 + 14 on each side), 45 % of the screen's narrow side at the middle. */
private const val RING_WIDTH = 172f
private const val MIDDLE_SHARE = 0.45f

/** How much the logo grows as it fades, with no mark to land on. */
private const val FADE_GROWS = 1.15f

/** The drawable `mark`: its viewport, the drawing's scale, and where the drawing's middle falls in it. */
private const val MARK_VIEWPORT = 160f
private const val MARK_SCALE = 0.8434f
private const val MARK_MIDDLE_X = 100f * MARK_SCALE + 23.1f - 20f
private const val MARK_MIDDLE_Y = 100f * MARK_SCALE + 15.7f - 20f

private val Brown = Color(0xFF502F16)
private val Red = Color(0xFFF45246)
private val HOLES = listOf(Offset(100f, 74f), Offset(122.5f, 113f), Offset(77.5f, 113f))

private fun part(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

/** Exactly [a] at 0 and [b] at 1: the flight's last frame is the target's very place. */
private fun mix(a: Float, b: Float, x: Float): Float = a * (1 - x) + b * x

private fun outCubic(x: Float): Float = 1 - (1 - x).pow(3)

private fun inOutCubic(x: Float): Float = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).pow(3) / 2

/** Ease-out-back, overshooting by 1.9: 0 at 0, 1 at 1, above 1 between. */
private fun outBack(x: Float): Float {
    val c = 1.9f
    return 1 + (c + 1) * (x - 1).pow(3) + c * (x - 1).pow(2)
}
