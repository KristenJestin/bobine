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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import org.bobine.core.Opens
import org.bobine.core.Picture
import org.bobine.core.PlaylistCard
import org.bobine.core.PlaylistLine

// My list, a playlist, and the sheet "Add to a playlist" (#237).

/** My list: the playlists in a row above, the favourites as a grid of posters, the last added first. */
@Composable
internal fun ListsScreen(model: ListsModel, grid: LazyGridState, open: (Page) -> Unit, back: (() -> Unit)?) {
    // Asked again each time it shows anew: back from a page, or the app back from another.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) model.refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar("My list", back)
        when (val state = model.state) {
            Load.Loading -> LoadingGrid()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> {
                val cards = model.myList(state.value)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(108.dp),
                    state = grid,
                    modifier = Modifier.fillMaxSize().testTag("my-list-grid"),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (state.value.playlists.isNotEmpty()) {
                        item(key = "playlists", span = { GridItemSpan(maxLineSpan) }) {
                            PlaylistsRow(state.value.playlists) { open(Page.Playlist(it.id, it.name)) }
                        }
                    }
                    if (cards.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) { EmptyList() }
                    } else {
                        if (state.value.playlists.isNotEmpty()) {
                            item(key = "favourites", span = { GridItemSpan(maxLineSpan) }) { Heading("Films and series") }
                        }
                        items(cards, key = { it.key }) { card ->
                            PosterCard(card, Modifier.animateItem()) { open(card.page()) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
}

/** Empty: what My list holds, and how to fill it. */
@Composable
private fun EmptyList() {
    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp).testTag("my-list-empty"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Plus, contentDescription = null, tint = Muted, modifier = Modifier.size(28.dp))
        Text(MY_LIST_EMPTY, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Text(MY_LIST_HOW, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun PlaylistsRow(playlists: List<PlaylistCard>, onOpen: (PlaylistCard) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("Playlists")
        // The grid's side padding is the row's: it scrolls to the screen's edges.
        LazyRow(
            Modifier.fillMaxWidth().testTag("playlists"),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(playlists, key = { it.id }) { playlist -> PlaylistTile(playlist) { onOpen(playlist) } }
        }
    }
}

/** A playlist's card: the mosaic of its first four posters, its name and its count. */
@Composable
private fun PlaylistTile(playlist: PlaylistCard, onOpen: () -> Unit) {
    Column(
        Modifier.width(132.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen).testTag("playlist-${playlist.name}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(10.dp))) {
            Mosaic(playlist.mosaic, playlist.name)
        }
        Text(playlist.name, color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(titles(playlist.count), color = Muted, fontSize = 12.sp, maxLines = 1)
    }
}

/**
 * The posters of a playlist's card, as the desktop places them: one covers it, two share it side
 * by side, three take three quarters and leave the fourth to the ground, four a quarter each.
 */
@Composable
private fun Mosaic(posters: List<Picture>, name: String) {
    val gap = 2.dp
    when (posters.size) {
        0 -> Initial(name)
        1 -> ServerImage(posters[0], Images.POSTER, Modifier.fillMaxSize())
        2 -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            posters.forEach { ServerImage(it, Images.POSTER / 2, Modifier.weight(1f).fillMaxHeight()) }
        }
        else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            posters.take(4).chunked(2).forEach { pair ->
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    pair.forEach { ServerImage(it, Images.POSTER / 2, Modifier.weight(1f).fillMaxHeight()) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * A playlist's page: its name and count, Play all, then its titles in order. A tap opens a title's
 * page; a long press takes it out, with Undo for a few seconds.
 */
@Composable
internal fun PlaylistScreen(model: PlaylistModel, list: LazyListState, open: (Page) -> Unit, back: () -> Unit) {
    val play = LocalPlay.current
    Box(Modifier.fillMaxSize().background(Ink)) {
        Column(Modifier.fillMaxSize()) {
            Bar(model.name, back)
            when (val state = model.state) {
                Load.Loading -> LoadingGrid()
                is Load.Failed -> Failure(state) { model.load() }
                is Load.Ready -> {
                    val lines = model.lines
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize().testTag("playlist"),
                        contentPadding = PaddingValues(bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        item(key = "head") {
                            Row(
                                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (lines.isNotEmpty()) {
                                    PlayButton("Play all", Modifier.testTag("play-all")) { model.playAll()?.let(play) }
                                }
                                Text(titles(lines.size), color = Muted, fontSize = 13.sp)
                            }
                        }
                        if (lines.isEmpty()) item(key = "empty") { Quiet(PLAYLIST_EMPTY) }
                        items(lines, key = { it.entry }) { line ->
                            PlaylistRow(line, Modifier.animateItem(), onOpen = { open(line.page()) }, onTakeOut = { model.takeOut(line) })
                        }
                    }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter)) {
            UndoBar(model)
            PlaylistFailure(model)
        }
    }
}

private fun PlaylistLine.page(): Page = when (opens) {
    Opens.Film -> Page.Film(page)
    Opens.Series -> Page.Series(page, season)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaylistRow(line: PlaylistLine, modifier: Modifier, onOpen: () -> Unit, onTakeOut: () -> Unit) {
    Row(
        modifier.fillMaxWidth().combinedClickable(onLongClick = onTakeOut, onClick = onOpen).padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("playlist-line"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(8.dp))) {
            ServerImage(line.picture, Images.STILL, Modifier.fillMaxSize())
            if (line.picture == null) Initial(line.title)
            line.progress?.takeUnless { line.watched }?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(line.title, color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (line.caption.isNotEmpty()) Text(line.caption, color = Muted, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            watchedLine(line)?.let { Text(it, color = Muted, fontSize = 12.sp) }
        }
    }
}

/** Taken out: the line at the bottom, Undo on it, while the server has not been asked. */
@Composable
private fun UndoBar(model: PlaylistModel) {
    val taken = model.taken
    val last = remember { mutableStateOf("") }
    SideEffect { if (taken != null) last.value = taken.label() }
    AnimatedVisibility(taken != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Row(
            Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(10.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(10.dp))
                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).testTag("taken-out"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Taken out: ${taken?.label() ?: last.value}",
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

/** Why the server did not take a change: a few seconds at the bottom. */
@Composable
private fun PlaylistFailure(model: PlaylistModel) {
    val said = model.said
    LaunchedEffect(said) {
        if (said != null) {
            delay(4_000)
            model.dismiss(said)
        }
    }
    AnimatedVisibility(said != null, enter = fadeIn() + slideInVertically { it / 2 }, exit = fadeOut()) {
        Text(
            said?.line.orEmpty(),
            color = Cream,
            fontSize = 14.sp,
            modifier = Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(10.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp).testTag("playlist-failed"),
        )
    }
}

/**
 * The sheet "Add to a playlist" of a title: the playlists, checked when they hold it, and New
 * playlist, whose name is typed here. A press shows at once; a refusal says why.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistSheet(title: String, item: String, series: Boolean, onDismiss: () -> Unit) {
    val playlists = LocalPlaylists.current ?: return
    val picker = remember(item) { playlists.picker(item, series) }
    var naming by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Raised, contentColor = Cream) {
        Column(Modifier.fillMaxWidth().imePadding().padding(bottom = 12.dp).testTag("playlist-sheet")) {
            Text("Add to a playlist", color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 24.dp))
            Text(title, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp))
            Spacer(Modifier.height(8.dp))
            picker.told?.let { SheetLine(it, Cream, "playlist-told") }
            picker.error?.let { SheetLine(it, Danger, "playlist-error") }
            when (val choices = picker.choices) {
                Load.Loading -> Text("…", color = Muted, modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
                is Load.Failed -> Text(choices.why, color = Danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
                is Load.Ready -> picker.lines.forEach { line ->
                    Row(
                        Modifier.fillMaxWidth().testTag("playlist-choice")
                            .clickable(enabled = line.id != null && !line.checked) { line.id?.let(picker::pick) }
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Icon(if (line.checked) Icons.Check else Icons.Plus, contentDescription = if (line.checked) "In it" else null, tint = Cream, modifier = Modifier.size(22.dp))
                        Text(line.name, color = Cream, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val name = naming
            if (name == null) {
                Row(
                    Modifier.fillMaxWidth().testTag("new-playlist").clickable { naming = "" }.padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Box(Modifier.size(22.dp).border(1.dp, Line, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Plus, contentDescription = null, tint = Cream, modifier = Modifier.size(14.dp))
                    }
                    Text("New playlist", color = Cream, fontSize = 15.sp)
                }
            } else {
                val create = { if (picker.make(name)) naming = null }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { naming = it },
                        modifier = Modifier.weight(1f).testTag("new-playlist-name"),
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
                            .padding(horizontal = 12.dp, vertical = 12.dp).testTag("new-playlist-create"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetLine(line: String, color: androidx.compose.ui.graphics.Color, tag: String) {
    Text(line, color = color, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag(tag))
}
