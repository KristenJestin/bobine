package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.Card
import kotlinx.coroutines.delay
import org.bobine.core.Opens

/**
 * A poster with its title and caption under it, how far it was watched, a favourite's heart
 * unless the page says no [hearts] (#327), the watchlist's bookmark unless it says no
 * [bookmarks] (#358), and whether it is a movie or a series unless it says no [kinds] (#385): a
 * library's page, where every poster is of one kind. A tap opens its page; a long press its
 * actions ([PosterSheet]), where the browser marks titles.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PosterCard(
    card: Card,
    modifier: Modifier = Modifier,
    hearts: Boolean = true,
    bookmarks: Boolean = true,
    kinds: Boolean = true,
    /** The watchlist's page (#338): its long press takes the title out of it. */
    onRemoveFromWatchlist: (() -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val marks = LocalMarks.current
    var acting by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val playlists = LocalPlaylists.current
    if (acting && marks != null) {
        PosterSheet(card, marks, onOpen, onAddToPlaylist = playlists?.let { { adding = true } }, onRemoveFromWatchlist = onRemoveFromWatchlist) { acting = false }
    }
    // An episode's card is keyed by the episode: the episode goes in, not its series.
    if (adding) AddToPlaylistSheet(card.title, card.key, series = card.opens == Opens.Series && card.key == card.id) { adding = false }
    PosterShape(
        modifier.clip(RoundedCornerShape(10.dp)).combinedClickable(onLongClick = marks?.let { { acting = true } }, onClick = onOpen),
        lines = {
            CardTitle(card.title)
            card.caption?.let { CardCaption(it) }
        },
    ) {
        ServerImage(card.poster, Images.POSTER, Modifier.fillMaxSize())
        if (card.poster == null) Initial(card.title)
        val progress = marks.progress(card)
        progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(8.dp).testTag("poster-progress")) }
        // An episode's card stands for its series, which it opens.
        if (kinds) KindMark(movie = card.opens == Opens.Film, raised = progress != null, Modifier.align(Alignment.BottomStart))
        PictureMarks(heart = hearts && marks.favourite(card), bookmark = bookmarks && marks.inWatchlist(card), Modifier.align(Alignment.TopEnd))
    }
}

/**
 * A poster's shape: its picture 2:3 ([picture] added to it, [content] in it), then its [lines]. A
 * poster and its placeholder (#323) are this one shape: nothing moves when one takes the other's place.
 */
@Composable
internal fun PosterShape(
    modifier: Modifier,
    picture: Modifier = Modifier,
    lines: @Composable ColumnScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp)).then(picture),
            content = content,
        )
        lines()
    }
}

/** A card's title, under its picture; null, its placeholder (#323). */
@Composable
internal fun CardTitle(title: String?) {
    CardLine(title, 13.sp, FontWeight.Medium, Cream, placeholder = 0.8f)
}

/** The line under a card's title; null, its placeholder (#323). */
@Composable
internal fun CardCaption(caption: String?) {
    CardLine(caption, 12.sp, null, Muted, placeholder = 0.5f)
}

/**
 * One line of a card, or with no [text] its placeholder: a bar [placeholder] of the card's width,
 * of the line's own height whatever the font's size, as a blank line of the same style.
 */
@Composable
private fun CardLine(text: String?, size: TextUnit, weight: FontWeight?, color: Color, placeholder: Float) {
    if (text != null) {
        Text(text, color = color, fontSize = size, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else {
        Text(
            " ",
            color = Color.Transparent,
            fontSize = size,
            fontWeight = weight,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth(placeholder).clip(RoundedCornerShape(4.dp)).background(Raised),
        )
    }
}

/**
 * A title's marks on its picture, at the top right, each a small cream mark on a dark disc: a
 * favourite's heart (#327) in the corner, the watchlist's bookmark (#358) at its left, or alone in
 * the corner. Drawn over the picture, a mark that comes late moves nothing. A screen reader says
 * `Favorite` and [IN_WATCHLIST_SAID] with the title it is drawn on.
 */
@Composable
internal fun PictureMarks(heart: Boolean, bookmark: Boolean, modifier: Modifier = Modifier) {
    if (!heart && !bookmark) return
    Row(modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (bookmark) PictureMark(Icons.Bookmark, IN_WATCHLIST_SAID, "bookmark")
        if (heart) PictureMark(Icons.Heart, "Favorite", "heart")
    }
}

@Composable
private fun PictureMark(icon: ImageVector, said: String, tag: String) {
    Box(Modifier.size(22.dp).clip(CircleShape).background(Ink.copy(alpha = 0.8f)).testTag(tag), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = said, tint = Cream, modifier = Modifier.size(12.dp))
    }
}

/**
 * Whether a title is a movie or a series (#385), at the bottom left of its picture: a strip of film
 * or a television, cream on the marks' dark ground. [raised] above the progress line a poster draws
 * 8 dp from its bottom, 3 dp high, with 4 dp between them: both stay whole. A screen reader says
 * `Movie` or `TV show` with the title, unless the card already says its kind in words ([said]).
 */
@Composable
internal fun KindMark(movie: Boolean, raised: Boolean, modifier: Modifier = Modifier, said: Boolean = true) {
    Box(
        modifier.padding(start = 6.dp, bottom = if (raised) 15.dp else 6.dp).size(22.dp).clip(RoundedCornerShape(6.dp))
            .background(Ink.copy(alpha = 0.8f)).testTag(if (movie) "kind-movie" else "kind-series"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (movie) Icons.Movie else Icons.Television,
            contentDescription = if (!said) null else if (movie) "Movie" else "TV show",
            tint = Cream,
            modifier = Modifier.size(13.dp),
        )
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
        Box(Modifier.fillMaxWidth(done.coerceIn(0f, 1f)).height(3.dp).background(Coral))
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
        Text(failed.why, color = Danger, fontSize = 14.sp, textAlign = TextAlign.Center)
        Pill("Try again", selected = false, onClick = retry)
    }
}

@Composable
internal fun Quiet(line: String) {
    Text(line, color = Muted, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp))
}

@Composable
internal fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ground by animateColorAsState(if (selected) Cream else Raised, tween(200), label = "pill")
    val ink by animateColorAsState(if (selected) Ink else Cream, tween(200), label = "pill-ink")
    PillShape(label, ink, modifier.clip(CircleShape).background(ground).border(1.dp, Line, CircleShape).clickable(onClick = onClick))
}

@Composable
private fun PillShape(label: String, ink: Color, modifier: Modifier) {
    // Its height was its line's: the tighter lines leave it as it was (#282).
    Box(modifier.heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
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

/** How long a page's content takes to come over its placeholders (#300). */
internal const val ARRIVING_MS = 180

/**
 * How long a page waits for its content before it shows placeholders (#300): longer than its slide
 * (320 ms), so what comes while the page enters shows none.
 */
internal const val PLACEHOLDERS_AFTER_MS = 400L

/**
 * What a page shows of [state], and its changes (#300), the one transition every page shares: the
 * new content comes in a short cross-fade over the one before, nothing grows or slides. Each is
 * drawn on the ground, and the one before stays whole under the new one until it is in: what both
 * show at the same place (a person's photo and name) does not blink. The system's setting that
 * turns animations off reaches Compose's clock, which then makes the fade nothing.
 */
@Composable
internal fun <S : Load<*>?> Arriving(state: S, modifier: Modifier = Modifier, content: @Composable (S) -> Unit) {
    AnimatedContent(
        targetState = state,
        modifier = modifier,
        transitionSpec = { fadeIn(tween(ARRIVING_MS)) togetherWith fadeOut(snap(ARRIVING_MS)) using null },
        contentKey = { it?.javaClass },
        label = "arriving",
    ) { shown ->
        Box(Modifier.fillMaxSize().background(Ink)) { content(shown) }
    }
}

/**
 * Placeholders, breathing, once the page waited [PLACEHOLDERS_AFTER_MS] for its content (#300):
 * content that comes sooner shows none.
 */
@Composable
internal fun Placeholders(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(PLACEHOLDERS_AFTER_MS)
        late = true
    }
    if (!late) return
    val breathing = rememberInfiniteTransition(label = "loading")
    val alpha by breathing.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    Box(modifier.alpha(alpha).testTag("placeholder")) { content() }
}

/** A heading over a page's posters (a person's Films); [modifier] draws its placeholder. */
@Composable
internal fun ShelfHeading(heading: String, modifier: Modifier = Modifier, color: Color = Cream) {
    Box(Modifier.padding(top = 8.dp)) {
        Text(heading, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = modifier)
    }
}

/**
 * Posters on their way, as [PosterGrid] lays them out (#300); [heading] over them when the page's
 * titles come under one, the way a person's grid has it: under the face by the grid's gap (16 dp),
 * the heading's own height and paddings.
 */
@Composable
internal fun LoadingGrid(heading: Boolean = false) {
    Placeholders(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(108.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = if (heading) 16.dp else 8.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            userScrollEnabled = false,
        ) {
            if (heading) {
                // A grid's item takes the whole width: the 72 dp bar is the text's inside it, a blank
                // line of the real heading's height.
                item(span = { GridItemSpan(maxLineSpan) }) {
                    ShelfHeading(" ", Modifier.width(72.dp).clip(RoundedCornerShape(6.dp)).background(Raised), color = Color.Transparent)
                }
            }
            items(12) {
                Column(Modifier.testTag("placeholder-poster"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Raised))
                    Box(Modifier.fillMaxWidth(0.7f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(Raised))
                }
            }
        }
    }
}

/**
 * A title's page on its way (#300): the shape of its top ([TitleHeader], or [picture] when the page
 * has another), Play and the actions; Back at once, and the [title] when the page knew it.
 */
@Composable
internal fun TitlePlaceholder(back: () -> Unit, title: String = "", picture: Modifier = Modifier.height(titleHeaderHeight())) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(22.dp)) {
        Box(Modifier.fillMaxWidth().then(picture).testTag("title-placeholder")) {
            Placeholders(Modifier.matchParentSize()) { Box(Modifier.fillMaxSize().background(Raised)) }
            BackButton(back, Modifier.statusBarsPadding().padding(4.dp).clip(CircleShape).background(Ink.copy(alpha = 0.55f)))
            if (title.isNotEmpty()) {
                Text(
                    title,
                    color = Cream,
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 28.sp,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp).padding(bottom = 8.dp),
                )
            }
        }
        Placeholders(Modifier.padding(horizontal = 16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth().height(48.dp).clip(CircleShape).background(Raised))
                Box(Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(12.dp)).background(Raised))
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

/**
 * The top of a title's page: its backdrop fading into the ground, back over it, its title (its
 * [logo] when the server has one), facts and [under] them.
 */
@Composable
internal fun Header(
    backdrop: org.bobine.core.Picture?,
    poster: org.bobine.core.Picture?,
    title: String,
    facts: String,
    rating: Float?,
    back: () -> Unit,
    logo: org.bobine.core.Picture? = null,
    under: @Composable () -> Unit = {},
) {
    TitleHeader(
        title, facts, rating, back,
        backdrop = { ServerImage(backdrop ?: poster, Images.BACKDROP, it) },
        logo = serverLogo(logo),
        withLogo = logo != null,
        under = under,
    )
}

/**
 * The top of a title's page, whatever holds its images (the server, or a download): the [backdrop]
 * large, fading into the ground, back over it; over its lower part the title, the facts ending
 * with the rating (`2014 · 2h 21m · PG-13 · ★ 6.6`), and [under] them (a film's genres). No
 * poster: the backdrop is the picture (#283). A title [withLogo] shows its [logo] in place of its
 * name once it is here ([TitleName]).
 */
@Composable
internal fun TitleHeader(
    title: String,
    facts: String,
    rating: Float?,
    back: () -> Unit,
    backdrop: @Composable (Modifier) -> Unit,
    logo: ImageBitmap? = null,
    withLogo: Boolean = false,
    under: @Composable () -> Unit = {},
) {
    val height = titleHeaderHeight()
    val line = listOfNotNull(facts.ifEmpty { null }, rating?.let { "★\u00A0%.1f".format(java.util.Locale.US, it) }).joinToString(" · ")
    Box(Modifier.fillMaxWidth().heightIn(min = height).testTag("title-header")) {
        Box(Modifier.matchParentSize()) {
            backdrop(Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.35f to Ink.copy(alpha = 0.1f), 0.98f to Ink)))
        }
        BackButton(back, Modifier.statusBarsPadding().padding(4.dp).clip(CircleShape).background(Ink.copy(alpha = 0.55f)))
        Column(
            Modifier.align(Alignment.BottomStart).padding(top = 120.dp).padding(horizontal = 16.dp).padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TitleName(title, logo, withLogo)
            if (line.isNotEmpty()) Text(line, color = Muted, fontSize = 13.sp, modifier = Modifier.testTag("facts"))
            under()
        }
    }
}

/** How high a title's top is: about 310 dp on a phone 360 dp wide; less when the screen is low (landscape). */
@Composable
internal fun titleHeaderHeight(): Dp {
    val screen = LocalConfiguration.current
    return minOf(screen.screenWidthDp * 310f / 360f, screen.screenHeightDp * 0.55f, 420f).dp
}

/**
 * The size a logo of [width] by [height] pixels is drawn at in [room] (its widest and its tallest,
 * in pixels): as large as fits, as on the Home, never distorted (#373).
 */
internal fun logoFit(width: Int, height: Int, room: Size): Size {
    val scale = minOf(room.width / width, room.height / height)
    return Size(width * scale, height * scale)
}

/** The most a title's logo takes of its page's height (#373): it never pushes the page down. */
private val LOGO_HEIGHT = 88.dp

/** The widest a title's logo is drawn: the same on the Home and on its page. */
internal val LOGO_WIDTH = 280.dp

/**
 * A title's [name] in text, or its [logo] once it is here (#373), fitted ([logoFit]) at the bottom
 * left, over the facts. A title [withLogo] keeps the logo's room from the start, so that nothing
 * under it moves when the logo comes, or when it never does. The name stays laid out under the
 * logo, only not drawn: TalkBack reads it, as the page's heading.
 */
@Composable
private fun TitleName(name: String, logo: ImageBitmap?, withLogo: Boolean) {
    BoxWithConstraints(if (withLogo) Modifier.heightIn(min = LOGO_HEIGHT) else Modifier, contentAlignment = Alignment.BottomStart) {
        Text(
            name,
            color = Cream,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 28.sp,
            modifier = Modifier.semantics { heading() }.drawWithContent { if (logo == null) drawContent() },
        )
        if (logo != null) {
            val density = LocalDensity.current
            val fitted = with(density) { logoFit(logo.width, logo.height, Size(minOf(maxWidth, LOGO_WIDTH).toPx(), LOGO_HEIGHT.toPx())) }
            Image(
                logo,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.size(with(density) { fitted.width.toDp() }, with(density) { fitted.height.toDp() }).testTag("title-logo"),
            )
        }
    }
}

@Composable
internal fun Paragraph(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp, modifier = modifier.padding(horizontal = 16.dp))
}

/**
 * [keys] each once (#333): the server may give a key twice (Jellyfin gives a playlist's line the
 * title's own id, a row may hold a title twice), and a lazy list given a key twice closes the app.
 * The first keeps its key; each next one gets one of its own, `<key>#2`, `#3`, never another's.
 */
internal fun keyedOnce(keys: List<String>): List<String> {
    val used = keys.toHashSet()
    val counts = HashMap<String, Int>()
    return keys.map { key ->
        val n = (counts[key] ?: 0) + 1
        counts[key] = n
        if (n == 1) key else generateSequence(n) { it + 1 }.map { "$key#$it" }.first { used.add(it) }
    }
}

/** [items] in a lazy list, keyed by [key], each key once ([keyedOnce]). */
internal fun <T> LazyListScope.itemsOnce(items: List<T>, key: (T) -> String, content: @Composable LazyItemScope.(T) -> Unit) {
    val keys = keyedOnce(items.map(key))
    itemsIndexed(items, key = { at, _ -> keys[at] }) { _, item -> content(item) }
}

/** [items] in a lazy grid, keyed by [key], each key once ([keyedOnce]). */
internal fun <T> LazyGridScope.itemsOnce(items: List<T>, key: (T) -> String, content: @Composable LazyGridItemScope.(T) -> Unit) {
    val keys = keyedOnce(items.map(key))
    itemsIndexed(items, key = { at, _ -> keys[at] }) { _, item -> content(item) }
}
