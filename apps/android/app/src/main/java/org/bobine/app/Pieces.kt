package org.bobine.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.Card
import org.bobine.core.Opens

/**
 * A poster with its title and caption under it, and how far it was watched. A tap opens its page;
 * a long press its actions ([PosterSheet]), where the browser marks titles.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PosterCard(card: Card, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val marks = LocalMarks.current
    var acting by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val playlists = LocalPlaylists.current
    if (acting && marks != null) {
        PosterSheet(card, marks, onOpen, onAddToPlaylist = playlists?.let { { adding = true } }) { acting = false }
    }
    // An episode's card is keyed by the episode: the episode goes in, not its series.
    if (adding) AddToPlaylistSheet(card.title, card.key, series = card.opens == Opens.Series && card.key == card.id) { adding = false }
    val watched = marks?.watched(card) == true
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).combinedClickable(onLongClick = marks?.let { { acting = true } }, onClick = onOpen),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))) {
            ServerImage(card.poster, Images.POSTER, Modifier.fillMaxSize())
            if (card.poster == null) Initial(card.title)
            card.progress?.takeUnless { watched }?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(8.dp)) }
        }
        Text(card.title, color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        card.caption?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** The title's first letter, where a poster has no picture. */
@Composable
internal fun Initial(title: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(title.firstOrNull()?.uppercase().orEmpty(), color = Muted, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Progress(done: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Cream.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(done.coerceIn(0f, 1f)).height(3.dp).background(Cream))
    }
}

/**
 * What fades and rises in the first time it shows, the first few a little after the one before.
 * [seen] holds the keys already shown: a row scrolled back into view is there at once.
 */
@Composable
internal fun Appearing(key: Any, order: Int, seen: MutableSet<Any>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shown = remember { MutableTransitionState(!seen.add(key)).apply { targetState = true } }
    val delay = if (order < 6) 60 * order else 0
    AnimatedVisibility(
        visibleState = shown,
        modifier = modifier,
        enter = fadeIn(tween(320, delayMillis = delay)) + slideInVertically(tween(320, delayMillis = delay)) { it / 6 },
    ) { content() }
}

/** Why a page could not load, and Try again; the sign-in when the server ended the session. */
@Composable
internal fun Failure(failed: Load.Failed, retry: () -> Unit) {
    if (failed.signedOut) {
        val signedOut = LocalSignedOut.current
        LaunchedEffect(failed) { signedOut(failed.why) }
        return
    }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(failed.why, color = Danger, fontSize = 14.sp)
        Pill("Try again", selected = false, onClick = retry)
    }
}

@Composable
internal fun Quiet(line: String) {
    Text(line, color = Muted, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(24.dp))
}

@Composable
internal fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ground by animateColorAsState(if (selected) Cream else Raised, tween(200), label = "pill")
    val ink by animateColorAsState(if (selected) Ink else Cream, tween(200), label = "pill-ink")
    // Its height was its line's: the tighter lines leave it as it was (#282).
    Box(
        modifier.clip(CircleShape).background(ground).border(1.dp, Line, CircleShape).clickable(onClick = onClick)
            .heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** A page's bar: back, and its title; a place of the bottom bar (#238) has no back. */
@Composable
internal fun Bar(title: String, back: (() -> Unit)?, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back != null) BackButton(back) else Spacer(Modifier.width(12.dp).height(48.dp))
        Text(title, color = Cream, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
internal fun BackButton(back: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = back, modifier = modifier.testTag("back")) {
        Icon(Icons.Back, contentDescription = "Back", tint = Cream)
    }
}

@Composable
internal fun LoadingGrid() {
    val breathing = rememberInfiniteTransition(label = "loading")
    val alpha by breathing.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    Column(Modifier.fillMaxSize().padding(16.dp).alpha(alpha), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(3) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(3) { Box(Modifier.weight(1f).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Raised)) }
            }
        }
    }
}

/**
 * Over a page whose picture runs up behind the status bar: once [scrolled] says the page left its
 * top, the ground fades in under the clock, so what passes there never mixes with it (#282). Put
 * before the page's scroll, so it stays at the window's top.
 */
@Composable
internal fun Modifier.statusBarShade(scrolled: () -> Boolean): Modifier {
    val asked by rememberUpdatedState(scrolled)
    val shaded by remember { derivedStateOf { asked() } }
    val shade = animateFloatAsState(if (shaded) 1f else 0f, tween(220), label = "status-bar")
    val top = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    // Read while drawing: a scroll redraws the shade, never the page.
    return drawWithContent {
        drawContent()
        if (shade.value > 0f) drawRect(Ink.copy(alpha = shade.value), size = Size(size.width, top))
    }
}

// A film's page and a series' page.

/** The top of a title's page: its backdrop fading into the ground, back over it, its poster and title. */
@Composable
internal fun Header(
    backdrop: org.bobine.core.Picture?,
    poster: org.bobine.core.Picture?,
    title: String,
    facts: String,
    rating: Float?,
    back: () -> Unit,
) {
    TitleHeader(
        title,
        facts,
        rating,
        back,
        backdrop = { ServerImage(backdrop ?: poster, Images.BACKDROP, it) },
        poster = {
            ServerImage(poster, Images.POSTER, it)
            if (poster == null) Initial(title)
        },
    )
}

/**
 * The top of a title's page, whatever holds its images (the server, or a download): the [backdrop]
 * fading into the ground, back over it, the [poster] and the title.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TitleHeader(
    title: String,
    facts: String,
    rating: Float?,
    back: () -> Unit,
    backdrop: @Composable (Modifier) -> Unit,
    poster: @Composable (Modifier) -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f)) {
            backdrop(Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ink.copy(alpha = 0.35f), Color.Transparent, Ink))))
        }
        BackButton(back, Modifier.statusBarsPadding().padding(4.dp).clip(CircleShape).background(Ink.copy(alpha = 0.5f)))
        Row(
            Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp).padding(top = 120.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.width(96.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))) {
                poster(Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f).padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, color = Cream, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
                // The rating beside the facts, under them when the line is full (a narrow phone, a
                // large font): never squeezed to one figure per line.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (facts.isNotEmpty()) Text(facts, color = Muted, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterVertically).testTag("facts"))
                    rating?.let {
                        Row(Modifier.align(Alignment.CenterVertically).testTag("rating"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Star, contentDescription = "Rating", tint = Cream, modifier = Modifier.size(14.dp))
                            Text("%.1f".format(java.util.Locale.US, it), color = Cream, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Paragraph(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp, modifier = modifier.padding(horizontal = 16.dp))
}
