package org.bobine.app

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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * The Home's pull to refresh (#346): Material's own (its distance, its threshold, its nested
 * scrolling), the mark in place of its disc and the page moving down with the finger. [pulled]
 * while the Home is asked again; the mark then ends and goes up with the page. [underBars]: the
 * page starts under the status bar (the featured picture on top), so it goes down by the top inset
 * too, and the mark waits whole below the bar and the camera's cutout.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePull(pulled: Boolean, underBars: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val state = rememberPullToRefreshState()
    val animations = StartLogo.animations()
    var phase by remember { mutableStateOf(PullPhase.Pulling) }
    LaunchedEffect(pulled) {
        if (pulled) {
            phase = PullPhase.Waiting
        } else if (phase == PullPhase.Waiting) {
            // The end shows where the mark waited: the page goes up after it.
            if (animations) {
                phase = PullPhase.Ending
                delay((END_S * 1000).toLong())
            }
            phase = PullPhase.Leaving
        }
    }
    LaunchedEffect(phase) {
        if (phase == PullPhase.Leaving) {
            snapshotFlow { state.distanceFraction }.first { it <= 0f }
            phase = PullPhase.Pulling
        }
    }
    val moving = animations && (phase == PullPhase.Waiting || phase == PullPhase.Ending)
    val seconds = reelSeconds(moving, phase)
    val threshold = PullToRefreshDefaults.PositionalThreshold
    // The status bar or the cutout, the larger: Material's distance stays, the page goes further.
    val inset = if (underBars) WindowInsets.statusBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding() else 0.dp
    PullToRefreshBox(
        isRefreshing = pulled || phase == PullPhase.Ending,
        onRefresh = onRefresh,
        modifier = modifier,
        state = state,
        indicator = {
            // In the room the page leaves below the inset, its middle halfway down.
            Reel(
                { pullPose(state.distanceFraction, phase, seconds.floatValue.takeIf { moving }) },
                MARK,
                Modifier.align(Alignment.TopCenter).graphicsLayer {
                    val scale = pullScale(state.distanceFraction, phase)
                    scaleX = scale
                    scaleY = scale
                    translationY = pullMarkTop(state.distanceFraction, threshold.toPx(), inset.toPx(), MARK.toPx())
                }.testTag("pull-mark"),
            )
        },
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { translationY = pullShift(state.distanceFraction, threshold.toPx(), inset.toPx()) }, content = content)
    }
}

/** How far the page goes down at [fraction] of the pull: the [threshold] and the top [inset], in pixels. */
internal fun pullShift(fraction: Float, threshold: Float, inset: Float): Float = fraction * (threshold + inset)

/** The top of the pull's mark, [mark] high: its middle halfway down the room the page leaves below the [inset], in pixels. */
internal fun pullMarkTop(fraction: Float, threshold: Float, inset: Float, mark: Float): Float =
    inset + (pullShift(fraction, threshold, inset) - inset) / 2 - mark / 2

/** The pull's mark, whole. */
private val MARK = 40.dp
