package org.bobine.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import org.bobine.core.Card
import org.bobine.core.Opens
import org.bobine.core.WatchDelay
import org.bobine.core.WatchlistPage

// The watchlist's tile on the Home, its page, and its lines in the Settings (#338).

/** How many posters the tile fans out. */
private const val FAN = 3

/** A poster of the tile's fan, and how far each lies right of the one before it. */
private val FAN_POSTER_WIDTH = 56.dp
private val FAN_POSTER_HEIGHT = 84.dp
private val FAN_STEP = 24.dp

/**
 * The watchlist's tile, across the Home under Continue watching: the next three posters to watch
 * fanned out, the first in front, a bookmark and `Watchlist`, then `24 to watch` (`Nothing to
 * watch`); a tap opens its page. With no [page] yet (a watchlist just chosen), its placeholder: the
 * same shape, so that nothing moves when it comes.
 */
@Composable
internal fun WatchlistTile(page: WatchlistPage?, onOpen: () -> Unit) {
    if (page == null) {
        Placeholders { WatchlistTilePlaceholder() }
        return
    }
    val posters = page.toWatch.take(FAN)
    TileShape(
        Modifier.clickable(role = Role.Button, onClick = onOpen).testTag("watchlist-tile"),
        fan = { Fan(posters) },
        words = toWatchLine(page.toWatch.size),
    )
}

/** The tile on its way (#323): its shape, no words, no posters. */
@Composable
internal fun WatchlistTilePlaceholder() {
    TileShape(Modifier.testTag("watchlist-tile-placeholder"), fan = { FanPlaceholder() }, words = null)
}

/** The tile's shape, and its placeholder's: the fan, the bookmark and the name, the count under it. */
@Composable
private fun TileShape(press: Modifier, fan: @Composable BoxScope.() -> Unit, words: String?) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(shape).background(Raised).border(1.dp, Line, shape)
            .then(press).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(FAN_POSTER_WIDTH + FAN_STEP * (FAN - 1)).aspectRatio(104f / 84f), content = fan)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(Icons.Bookmark, contentDescription = null, tint = if (words != null) Cream else Line, modifier = Modifier.size(16.dp))
                Text(
                    "Watchlist",
                    color = if (words != null) Cream else Line,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            CardCaption(words)
        }
        Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
    }
}

/** The next [posters] to watch, fanned out from the left, the first in front; none, an empty poster. */
@Composable
private fun BoxScope.Fan(posters: List<Card>) {
    if (posters.isEmpty()) {
        FanPoster(0) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon(Icons.BookmarkOutline, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp)) } }
        return
    }
    // Drawn from the last, so that the first lies over the others.
    posters.withIndex().reversed().forEach { (at, card) ->
        FanPoster(at) {
            ServerImage(card.poster, Images.POSTER / 2, Modifier.fillMaxSize())
            if (card.poster == null) Initial(card.title)
        }
    }
}

@Composable
private fun BoxScope.FanPlaceholder() {
    (FAN - 1 downTo 0).forEach { at -> FanPoster(at) {} }
}

/** The poster at [at] in the fan, ringed with the tile's ground where it lies over the next. */
@Composable
private fun BoxScope.FanPoster(at: Int, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier.align(Alignment.CenterStart).offset(x = FAN_STEP * at).width(FAN_POSTER_WIDTH).aspectRatio(2f / 3f)
            .border(2.dp, Raised, shape).padding(2.dp).clip(shape).background(Line).border(1.dp, Line, shape),
        content = content,
    )
}

/**
 * The watchlist's page (version B of the mockup): `Watchlist` and how many are to watch, Play all,
 * the posters to watch three by three in the playlist's order, then `Watched`, one line each, its
 * poster small and greyed, when it leaves, and Keep. One list: a long watchlist scrolls as one.
 */
@Composable
internal fun WatchlistScreen(model: WatchlistModel, list: LazyListState, open: (Page) -> Unit, back: () -> Unit) {
    val play = LocalPlay.current
    // Read again when the page shows again: back from a title's page, or the app back from another.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) model.refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Box(Modifier.fillMaxSize().background(Ink)) {
        Column(Modifier.fillMaxSize()) {
            Bar("Watchlist", back)
            Arriving(model.state) { state ->
                when (state) {
                    Load.Loading -> LoadingGrid()
                    is Load.Failed -> Failure(state) { model.load() }
                    is Load.Ready -> if (state.value == null) {
                        Quiet(NO_WATCHLIST)
                    } else {
                        val toWatch = model.toWatch
                        val watched = model.watched
                        LazyColumn(
                            state = list,
                            modifier = Modifier.fillMaxSize().testTag("watchlist"),
                            contentPadding = PaddingValues(bottom = 96.dp),
                        ) {
                            item(key = "head") {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    if (toWatch.isNotEmpty()) {
                                        PlayButton("Play all", Modifier.testTag("play-all")) { model.playAll()?.let(play) }
                                    }
                                    Text(toWatchLine(toWatch.size), color = Muted, fontSize = 13.sp, modifier = Modifier.testTag("to-watch"))
                                }
                            }
                            if (toWatch.isEmpty() && watched.isEmpty()) item(key = "empty") { Quiet(WATCHLIST_EMPTY) }
                            // Three posters a line, each line keyed by its first title, each key once (#333).
                            itemsOnce(toWatch.chunked(FAN), { line -> "to-watch-${line.first().id}" }) { line ->
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp).animateItem(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    line.forEach { card ->
                                        PosterCard(
                                            card,
                                            Modifier.weight(1f).testTag("watchlist-poster-${card.id}"),
                                            bookmarks = WATCHLIST_BOOKMARKS,
                                            onRemoveFromWatchlist = { model.remove(card) },
                                        ) { open(card.page()) }
                                    }
                                    repeat(FAN - line.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                            if (watched.isNotEmpty()) {
                                item(key = "watched-heading") {
                                    Text(
                                        "Watched",
                                        color = Cream,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp).testTag("watched-heading"),
                                    )
                                }
                            }
                            itemsOnce(watched, { "watched-${it.id}" }) { card ->
                                WatchedLine(card, Modifier.animateItem(), onOpen = { open(card.page()) }, onKeep = { model.keep(card) }, onRemove = { model.remove(card) })
                            }
                        }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter)) {
            WatchlistUndo(model)
            WatchlistFailure(model)
        }
    }
}

/**
 * A watched title: its poster small and greyed, its title, when it leaves, and Keep, which puts it
 * back above at once. A tap opens its page; a long press its actions, Remove from Watchlist among
 * them.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WatchedLine(card: Card, modifier: Modifier, onOpen: () -> Unit, onKeep: () -> Unit, onRemove: () -> Unit) {
    val marks = LocalMarks.current
    var acting by remember { mutableStateOf(false) }
    if (acting && marks != null) PosterSheet(card, marks, onOpen, onRemoveFromWatchlist = onRemove) { acting = false }
    Row(
        modifier.fillMaxWidth().combinedClickable(onLongClick = marks?.let { { acting = true } }, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp).testTag("watched-${card.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(44.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).border(1.dp, Line, RoundedCornerShape(6.dp)).alpha(0.45f)) {
            ServerImage(card.poster, Images.POSTER / 2, Modifier.fillMaxSize())
            if (card.poster == null) Initial(card.title)
            // Its line says when it leaves, not what it is (#385).
            KindMark(movie = card.opens == Opens.Film, raised = false, Modifier.align(Alignment.BottomStart))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(card.title, color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            card.caption?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Pill("Keep", selected = false, Modifier.testTag("keep-${card.id}"), onClick = onKeep)
    }
}

/** Taken out: the line at the bottom, Undo on it, while the server has not been asked. */
@Composable
private fun WatchlistUndo(model: WatchlistModel) {
    val taken = model.taken
    val last = remember { mutableStateOf("") }
    SideEffect { if (taken != null) last.value = taken.title }
    AnimatedVisibility(taken != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Row(
            Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(10.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(10.dp))
                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).testTag("taken-out"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Taken out: ${taken?.title ?: last.value}",
                color = Cream,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "Undo",
                color = Cream,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { model.undo() }.padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("undo"),
            )
        }
    }
}

/** Why the server did not take a change (none to answer: the page of the last start), a few seconds at the bottom. */
@Composable
private fun WatchlistFailure(model: WatchlistModel) {
    val said = model.said
    val last = remember { mutableStateOf("") }
    SideEffect { if (said != null) last.value = said.line }
    LaunchedEffect(said) {
        if (said != null) {
            delay(4_000)
            model.dismiss(said)
        }
    }
    AnimatedVisibility(said != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Text(
            said?.line ?: last.value,
            color = Cream,
            fontSize = 14.sp,
            modifier = Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(10.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp).testTag("watchlist-failed"),
        )
    }
}

/**
 * The Settings' lines of the watchlist: `Watchlist`, which opens the app's sheet (the playlists, None,
 * New playlist), and once one is chosen, `Remove watched titles` and its delays.
 */
@Composable
internal fun WatchlistSettings(model: WatchlistSettingsModel, line: @Composable (String, String?, Modifier, @Composable () -> Unit) -> Unit) {
    val choices = (model.choices as? Load.Ready)?.value ?: return
    var choosing by remember { mutableStateOf(false) }
    var delaying by remember { mutableStateOf(false) }
    line("Watchlist", "One of your playlists, shown as what you want to watch.", Modifier.clickable(role = Role.Button) { choosing = true }.testTag("watchlist-setting")) {
        Text(model.chosenName ?: "None", color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp))
    }
    if (choices.chosen != null) {
        line("Remove watched titles", "They leave the playlist on the server too.", Modifier.clickable(role = Role.Button) { delaying = true }.testTag("watchlist-delay")) {
            Text(choices.delay.label, color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
    model.error?.let { Text(it, color = Danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("watchlist-setting-error")) }
    if (choosing) {
        var naming by remember { mutableStateOf<String?>(null) }
        Sheet("Watchlist", "One of your playlists, shown as what you want to watch.", "watchlist-sheet", onDismiss = { choosing = false }) {
            Column(Modifier.imePadding()) {
                SheetLine("None", null, "watchlist-none", chosen = choices.chosen == null) {
                    choosing = false
                    model.choose(null)
                }
                choices.playlists.forEach { playlist ->
                    SheetLine(playlist.name, null, "watchlist-choice", chosen = playlist.id == choices.chosen) {
                        choosing = false
                        model.choose(playlist.id)
                    }
                }
                val name = naming
                if (name == null) {
                    Row(
                        Modifier.fillMaxWidth().testTag("watchlist-new").clickable { naming = "" }.padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Box(Modifier.size(22.dp).border(1.dp, Line, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Plus, contentDescription = null, tint = Cream, modifier = Modifier.size(14.dp))
                        }
                        Text("New playlist", color = Cream, fontSize = 15.sp)
                    }
                } else {
                    val create = {
                        if (model.make(name)) {
                            naming = null
                            choosing = false
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { naming = it },
                            modifier = Modifier.weight(1f).testTag("watchlist-new-name"),
                            placeholder = { Text("Name of the playlist", color = Muted) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { create() }),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Cream,
                                unfocusedBorderColor = Line,
                                cursorColor = Cream,
                                focusedTextColor = Cream,
                                unfocusedTextColor = Cream,
                            ),
                        )
                        Text(
                            "Create",
                            color = if (name.isBlank()) Muted else Cream,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.offset(x = 4.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled = name.isNotBlank()) { create() }
                                .padding(horizontal = 12.dp, vertical = 12.dp).testTag("watchlist-new-create"),
                        )
                    }
                }
            }
        }
    }
    if (delaying) {
        Sheet("Remove watched titles", "They leave the playlist on the server too.", "watchlist-delay-sheet", onDismiss = { delaying = false }) {
            WatchDelay.entries.forEach { delay ->
                SheetLine(delay.label, null, "watchlist-delay-${delay.name}", chosen = delay == choices.delay) {
                    delaying = false
                    model.chooseDelay(delay)
                }
            }
        }
    }
}
