package org.bobine.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.Featured

/** How long the titles take to cross-fade into each other. */
private const val CROSS_FADE_MS = 700

/**
 * The top of the Home (#238): one featured title at a time on its backdrop, full width, under the
 * status bar, fading into the ground: its logo or its name, its facts, Play (or Resume) and More
 * info. The titles cross-fade into each other ([Featuring] turns them) or follow a sideways swipe.
 * [over] sits over the picture: the mark and the menu. [height] is the picture's; [compact] (in
 * landscape) keeps the text short enough to fit it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeaturedTop(
    featuring: Featuring,
    height: Dp,
    compact: Boolean,
    onPlay: (Featured) -> Unit,
    onMore: (Featured) -> Unit,
    over: @Composable () -> Unit,
) {
    val shown = featuring.shown ?: return
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    var dragged by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxWidth().heightIn(min = height).testTag("featured")
            .pointerInput(featuring) {
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = {
                        if (dragged < -threshold) featuring.next() else if (dragged > threshold) featuring.previous()
                    },
                ) { change, amount ->
                    change.consume()
                    dragged += amount
                }
            },
    ) {
        Crossfade(shown, Modifier.matchParentSize(), animationSpec = tween(CROSS_FADE_MS), label = "featured-picture") { title ->
            Box(Modifier.fillMaxSize()) {
                ServerImage(title.backdrop, Images.BACKDROP, Modifier.fillMaxSize())
                // Dark enough under the status bar and the text, and into the ground at the bottom.
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            0f to Ink.copy(alpha = 0.55f),
                            0.25f to Color.Transparent,
                            0.55f to Ink.copy(alpha = 0.3f),
                            1f to Ink,
                        ),
                    ),
                )
            }
        }
        // In landscape the picture's height is short: the swipe is enough.
        val dots = featuring.titles.size > 1 && !compact
        Crossfade(shown, Modifier.align(Alignment.BottomStart).fillMaxWidth(), animationSpec = tween(CROSS_FADE_MS), label = "featured-text") { title ->
            Column(
                Modifier.fillMaxWidth().statusBarsPadding()
                    // Below the mark and the menu (the row over the picture), whatever the text's size.
                    // Under the dots the bottom gives back most of their extra room, so that what is
                    // above them hardly moves away from the picture's bottom.
                    .padding(start = 16.dp, end = 16.dp, top = 64.dp, bottom = if (compact) 8.dp else if (dots) 6.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
            ) {
                Headline(title, if (compact) 44.dp else 60.dp)
                if (title.facts.isNotEmpty()) {
                    Text(title.facts.joinToString(" · "), color = Cream.copy(alpha = 0.85f), fontSize = 13.sp)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PlayButton(title.play, Modifier.testTag("featured-play")) { onPlay(title) }
                    OutlinedButton(
                        onClick = { onMore(title) },
                        modifier = Modifier.height(48.dp).testTag("featured-more"),
                        border = BorderStroke(1.dp, Line),
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = Ink.copy(alpha = 0.35f), contentColor = Cream),
                        contentPadding = PaddingValues(horizontal = 18.dp),
                    ) { Text("More info", fontWeight = FontWeight.SemiBold) }
                }
                // Twice the room the rest is spaced by (#357): the dots belong to the picture, not to
                // the buttons above them.
                if (dots) Dots(featuring.titles.size, featuring.at, Modifier.padding(top = 10.dp))
            }
        }
        over()
    }
}

/** The title's logo, once it is here; its name in text until then, and where there is none. */
@Composable
private fun Headline(title: Featured, height: Dp) {
    val logo = title.logo
    val images = LocalImages.current
    val bitmap by produceState(logo?.let { images?.cached(it, Images.LOGO) }, logo) {
        value = logo?.let { images?.cached(it, Images.LOGO) }
        if (value == null && logo != null && images != null) value = images.load(logo, Images.LOGO)
    }
    val drawn = bitmap
    if (drawn != null) {
        Image(
            drawn,
            contentDescription = title.title,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            modifier = Modifier.widthIn(max = 280.dp).fillMaxWidth().height(height),
        )
    } else {
        Text(
            title.title,
            color = Cream,
            fontSize = 28.sp,
            lineHeight = 32.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Which title shows of how many: the current one longer, in full ink. */
@Composable
private fun Dots(count: Int, at: Int, modifier: Modifier = Modifier) {
    Row(modifier.testTag("featured-dots"), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { index ->
            val width by animateDpAsState(if (index == at) 18.dp else 6.dp, tween(300), label = "dot")
            Box(
                Modifier.height(6.dp).width(width).clip(CircleShape)
                    .background(if (index == at) Cream else Cream.copy(alpha = 0.35f)),
            )
        }
    }
}
