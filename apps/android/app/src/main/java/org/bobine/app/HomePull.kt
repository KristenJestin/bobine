package org.bobine.app

import androidx.compose.animation.core.animate
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

/**
 * The Home's pull to refresh (#346): Material's own (its distance, its threshold, its nested
 * scrolling), the mark in place of its disc and the page moving down with the finger. [pulled]
 * while the Home is asked again. Let go, the mark goes on in one movement until it ends (#359),
 * the page held down under it, then both go up. Material is told the refresh is over as soon as
 * the Home answers: the new rows show under the mark, the page scrolls, and a new pull is taken.
 * [underBars]: the page starts under the status bar (the featured picture on top), so it goes down
 * by the top inset too, and the mark waits whole below the bar and the camera's cutout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePull(pulled: Boolean, underBars: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val state = rememberPullToRefreshState()
    val animations = StartLogo.animations()
    var phase by remember { mutableStateOf(PullPhase.Pulling) }
    // Each let go asks the Home once; it and the answer are times on the mark's clock.
    var pulls by remember { mutableIntStateOf(0) }
    var letGo by remember { mutableFloatStateOf(0f) }
    var answered by remember { mutableStateOf<Float?>(null) }
    // Down from the let go until the mark ended, as a share of the pull: Material's own goes back
    // to nothing as soon as the Home answers.
    var held by remember { mutableFloatStateOf(0f) }
    val seconds = reelSeconds(animations && phase != PullPhase.Pulling)
    LaunchedEffect(pulls, pulled) {
        if (phase != PullPhase.Releasing || pulled) return@LaunchedEffect
        val answer = seconds.floatValue - letGo
        answered = answer
        snapshotFlow { released(seconds.floatValue - letGo, answer, animations) }.first { it }
        phase = PullPhase.Leaving
        if (animations) animate(held, 0f) { value, _ -> held = value } else held = 0f
        phase = PullPhase.Pulling
    }
    val shown = { pullShown(state.distanceFraction, held) }
    val threshold = PullToRefreshDefaults.PositionalThreshold
    // The status bar or the cutout, the larger: Material's distance stays, the page goes further.
    val inset = if (underBars) WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding() else 0.dp
    PullToRefreshBox(
        isRefreshing = pulled,
        onRefresh = {
            letGo = seconds.floatValue
            answered = null
            held = 1f
            phase = PullPhase.Releasing
            pulls++
            onRefresh()
        },
        modifier = modifier,
        state = state,
        indicator = {
            // In the room the page leaves below the inset, its middle halfway down.
            Reel(
                { pullPose(shown(), phase, seconds.floatValue - letGo, answered, animations) },
                MARK,
                Modifier.align(Alignment.TopCenter).graphicsLayer {
                    val scale = pullScale(shown(), phase)
                    scaleX = scale
                    scaleY = scale
                    translationY = pullMarkTop(shown(), threshold.toPx(), inset.toPx(), MARK.toPx())
                }.testTag("pull-mark"),
            )
        },
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationY = pullShift(shown(), threshold.toPx(), inset.toPx()) }, content = content)
    }
}

/** How far the page goes down at [fraction] of the pull: the [threshold] and the top [inset], in pixels. */
internal fun pullShift(fraction: Float, threshold: Float, inset: Float): Float = fraction * (threshold + inset)

/** The top of the pull's mark, [mark] high: its middle halfway down the room the page leaves below the [inset], in pixels. */
internal fun pullMarkTop(fraction: Float, threshold: Float, inset: Float, mark: Float): Float =
    inset + (pullShift(fraction, threshold, inset) - inset) / 2 - mark / 2

/** The pull's mark, whole. */
private val MARK = 40.dp
