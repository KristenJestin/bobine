package org.bobine.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlin.math.hypot
import kotlinx.coroutines.delay

// The player's mark on the screen (#345): its poses are `PlayerReel.kt`'s, read in the drawing.

/** The mark's size in the player, and beside the next episode's words. */
internal val PLAYER_MARK = 56.dp
internal val OFFER_MARK = 24.dp

/**
 * Seconds of a mark's movement, counted each frame while [moving], kept when it stops. Read it in
 * the drawing only: a frame then redraws the mark and composes nothing.
 */
@Composable
internal fun reelClock(moving: Boolean): MutableFloatState {
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (moving) {
            val from = clock.floatValue
            val first = withFrameNanos { it }
            while (true) withFrameNanos { clock.floatValue = from + (it - first) / 1e9f }
        }
    }
    return clock
}

/** The mark's size in a [small] window of [width] by [height]: the mark alone, as big as fits. */
internal fun markSize(small: Boolean, width: Dp, height: Dp): Dp = if (small) min(PLAYER_MARK, min(width, height) * 0.4f) else PLAYER_MARK

/**
 * The player's opening cover: a new [OpeningCover] for each opening of a stream (the first, and the
 * film going on with another mpv), made in the very composition it starts, so mpv's surface never
 * shows bare for a frame (#253). The server gave the playback before the player opened: its first
 * step is done; the second once the file is [loaded].
 */
@Composable
internal fun PlayerCover(opening: Boolean, loaded: Boolean, title: String?, onBack: () -> Unit, small: Boolean, markAtOnce: Boolean) {
    val openings = remember { Openings() }
    key(openings.count(opening)) {
        OpeningCover(opened = !opening, steps = if (loaded) 2 else 1, title = title, onBack = onBack, small = small, markAtOnce = markAtOnce)
    }
}

/** How many times the cover started opening, counted as the screen is composed: each start is a new one. */
internal class Openings {
    private var count = 0
    private var was = false

    fun count(opening: Boolean): Int {
        if (opening && !was) count++
        was = opening
        return count
    }
}

/**
 * What hides mpv's surface while a film opens: black, then past [MARK_AFTER_MS] (at once when
 * [markAtOnce]) the mark with the [steps] done (0 to 3; those done when it comes are lit at once)
 * and the title, Back from the first moment. Once the film is [opened], the circle opens over the
 * picture through the mark, a touch reaching the picture from its first frame; with the mark never
 * shown or the phone's animations off, today's fade. [onMark]: the mark showed.
 */
@Composable
internal fun OpeningCover(
    opened: Boolean,
    steps: Int,
    title: String?,
    onBack: () -> Unit,
    small: Boolean = false,
    markAtOnce: Boolean = false,
    onMark: () -> Unit = {},
) {
    val animations = StartLogo.animations()
    var markShown by remember { mutableStateOf(markAtOnce) }
    // A film ready sooner never shows it, not even as it fades.
    LaunchedEffect(opened) {
        if (opened) return@LaunchedEffect
        if (!markShown) delay(MARK_AFTER_MS)
        markShown = true
        onMark()
    }
    // The circle opens only over a mark that showed: a film ready sooner fades in as today.
    val circle = remember(opened) { opened && animations && markShown }
    var over by remember { mutableStateOf(false) }
    val clock = reelClock(animations && !over)
    val done = remember { mutableStateListOf<Float?>().apply { repeat(OPENING_STEPS) { add(if (it < steps) 0f else null) } } }
    val reached = if (opened) OPENING_STEPS else steps
    LaunchedEffect(reached) {
        for (i in 0 until reached) if (done[i] == null) done[i] = clock.floatValue
    }
    LaunchedEffect(circle) {
        if (circle) {
            delay((OPENING_END_S * 1000).toLong())
            over = true
        }
    }
    if (over) return
    val pose = { if (animations) openingPose(clock.floatValue, done) else openingStill(done.count { it != null }) }
    if (circle) {
        val end = { openingEnd(clock.floatValue, clock.floatValue - (done[OPENING_STEPS - 1] ?: clock.floatValue), done) }
        var markAt by remember { mutableStateOf(Offset.Unspecified) }
        var markRadius by remember { mutableFloatStateOf(0f) }
        Box(Modifier.fillMaxSize()) {
            OpeningCircle(end, { markAt }, { markRadius })
            PlayerLoading(title, onBack, pose, markShown = true, small = small, ending = end) { at, radius ->
                markAt = at
                markRadius = radius
            }
        }
    } else {
        AnimatedVisibility(!opened, enter = fadeIn(tween(0)), exit = fadeOut(tween(300))) {
            PlayerLoading(title, onBack, pose, markShown = markShown, small = small)
        }
    }
}

/**
 * The opening's end: black over the picture with a round hole through the mark's ring, the mark
 * growing out of the screen and coming to its middle. It draws over mpv's surface, which it leaves
 * untouched, and takes no touch.
 */
@Composable
private fun OpeningCircle(end: () -> OpeningEnd, markAt: () -> Offset, markRadius: () -> Float) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    Canvas(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }.testTag("opening-circle")) {
        val now = end()
        val from = markAt().takeIf { it.isSpecified }?.minus(origin) ?: center
        val reach = hypot(size.width / 2, size.height / 2)
        val radius = openingMarkRadius(now.open, markRadius().takeIf { it > 0f } ?: (PLAYER_MARK.toPx() / 2), reach)
        val middle = Offset(from.x + (center.x - from.x) * now.open, from.y + (center.y - from.y) * now.open)
        val hole = if (now.open > 0f) radius * HOLE_SHARE else 0f
        val cover = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(Offset.Zero, size))
            if (hole > 0f) addOval(Rect(middle, hole))
        }
        drawPath(cover, Color.Black)
        drawReel(now.pose, middle, radius / REEL_HALF)
    }
}

/** Half the square the mark fills, in units of its drawing ([Reel]'s box). */
private const val REEL_HALF = 96f

/** A network wait on the screen: its mark's pose and how dark the picture is, read in the drawing. */
internal class ShownWait(val pose: () -> ReelPose, val dim: () -> Float)

/**
 * The film waiting for the network, when [allowed] (no other mark on the screen): none until mpv
 * has waited ([buffering]) [MARK_AFTER_MS], then the mark, its arc the cache's filling ([percent])
 * never going back within one wait; once the film goes on, the holes jump once and it fades.
 */
@Composable
internal fun rememberNetworkWait(buffering: Boolean, percent: Long, allowed: Boolean): ShownWait? {
    val animations = StartLogo.animations()
    val wait = remember { NetworkWait() }
    var shown by remember { mutableStateOf(false) }
    var going by remember { mutableStateOf(false) }
    val clock = reelClock(animations && (shown || going))
    val filling = remember { mutableFloatStateOf(0f) }
    val shownAt = remember { mutableFloatStateOf(0f) }
    val goneAt = remember { mutableStateOf<Float?>(null) }
    val waiting = buffering && allowed
    LaunchedEffect(waiting, percent) {
        wait.see(waiting, percent)
        filling.floatValue = wait.filling
    }
    LaunchedEffect(waiting) {
        if (waiting) {
            delay(MARK_AFTER_MS)
            going = false
            goneAt.value = null
            shownAt.floatValue = clock.floatValue
            shown = true
        } else if (shown) {
            shown = false
            if (animations && allowed) {
                goneAt.value = clock.floatValue
                going = true
                delay((NETWORK_GONE_S * 1000).toLong())
            }
            going = false
        }
    }
    if (!shown && !going) return null
    return remember {
        ShownWait(
            pose = {
                val now = clock.floatValue
                networkMarkPose(filling.floatValue, goneAt.value?.let { now - it }, now - shownAt.floatValue, now, animations)
            },
            dim = {
                val now = clock.floatValue
                if (animations) NETWORK_DIM * networkComing(now - shownAt.floatValue) * (goneAt.value?.let { networkGoing(now - it) } ?: 1f) else NETWORK_DIM
            },
        )
    }
}

/**
 * The film waiting for the network: the picture a little darker and the mark at the middle.
 * [inButton]: the controls show, and their middle button carries the mark: nothing here but the
 * words a screen reader hears once, never each percent.
 */
@Composable
internal fun NetworkWaitMark(wait: ShownWait, inButton: Boolean, small: Boolean) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("network-wait")) {
        Box(
            Modifier.fillMaxSize().clearAndSetSemantics {
                contentDescription = "Waiting for the network"
                liveRegion = LiveRegionMode.Polite
            },
        )
        if (inButton) return@BoxWithConstraints
        Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black, alpha = wait.dim()) }
        Reel(wait.pose, markSize(small, maxWidth, maxHeight), Modifier.align(Alignment.Center).testTag("network-mark"))
    }
}

/** The network wait's mark at [seconds], faded in over its first moment; still with the phone's [animations] off. */
internal fun networkMarkPose(filling: Float, goneFor: Float?, shownFor: Float, seconds: Float, animations: Boolean): ReelPose {
    if (!animations) return networkStill(filling)
    val pose = networkPose(seconds, filling, goneFor)
    return pose.copy(alpha = pose.alpha * networkComing(shownFor))
}

/** A change of quality: the mark waiting over the last picture, still with the phone's animations off. */
@Composable
internal fun QualityMark() {
    val animations = StartLogo.animations()
    val clock = reelClock(animations)
    Box(Modifier.fillMaxSize().testTag("quality-changing"), contentAlignment = Alignment.Center) {
        Reel({ if (animations) waitingPose(clock.floatValue) else ReelPose() }, PLAYER_MARK)
    }
}

/** The server lost: the arc empties and the ball swings at the bottom, then hangs still; still at once with the phone's animations off. */
@Composable
internal fun LostMark() {
    val animations = StartLogo.animations()
    var swinging by remember { mutableStateOf(animations) }
    val clock = reelClock(swinging)
    LaunchedEffect(Unit) {
        if (swinging) {
            delay((LOST_STILL_S * 1000).toLong())
            swinging = false
        }
    }
    Reel({ lostPose(if (swinging) clock.floatValue else LOST_STILL_S) }, PLAYER_MARK, Modifier.testTag("lost-mark"))
}
