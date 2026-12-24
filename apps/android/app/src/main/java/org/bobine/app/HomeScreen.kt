package org.bobine.app

import android.content.res.Configuration
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import org.bobine.core.Card
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import org.bobine.core.Account
import org.bobine.core.Featured
import org.bobine.core.Library
import org.bobine.core.Opens

// The Home.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    model: HomeModel,
    list: LazyListState,
    account: Account,
    open: (Page) -> Unit,
    onOpenFile: () -> Unit,
    onSignOut: () -> Unit,
) {
    // Asked again each time the Home shows anew: back from a page, or the app back from another
    // (the observer is told the activity's state at once, then each change).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) model.refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val state = model.state
    val featuring = model.featuring
    // The rows in the viewer's order (#284). A title marked watched here since the Home was asked
    // leaves Continue watching at once (#286).
    val marks = LocalMarks.current
    val rows = (state as? Load.Ready)?.value?.let { home ->
        homeRows(home, marks, model.slots, model.myList, featured = featuring.shown != null, playlists = model.playlists)
    }.orEmpty()
    // The featured picture first: under the status bar, the mark and the menu over it, as before
    // (#238); lower, a card among the rows.
    val featuredTop = rows.firstOrNull()?.featured == true
    // The titles turn while their picture is seen: the Home on the screen (composed), the app in
    // front, the picture in the list's sight.
    val resumed = lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val inSight by remember(list) { derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.key == Slots.FEATURED } } }
    SideEffect { featuring.seen = rows.any { it.featured } && resumed && inSight }
    DisposableEffect(featuring) { onDispose { featuring.seen = false } }
    LaunchedEffect(featuring) { featuring.turn() }
    val play = LocalPlay.current
    // The Downloads only when the phone can keep some.
    val downloads = LocalDownloads.current?.let { { open(Page.Downloads) } }
    val menu: @Composable () -> Unit = { Menu(account, downloads, onOpenFile, { open(Page.Settings) }, onSignOut) }
    if (model.editing) EditHomeSheet(model) { model.editing = false }
    Column(Modifier.fillMaxSize().background(Ink)) {
        // No featured picture on top: the rows start at the top, under the mark, as before (#238).
        if (!featuredTop) {
            TopRow(title = true, menu)
            UpdateOnHome(PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp))
        }
        when (state) {
            Load.Loading -> LoadingRows()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> PullToRefreshBox(
                isRefreshing = model.pulled,
                onRefresh = { model.refresh(pull = true) },
                modifier = Modifier.fillMaxSize(),
            ) {
                // Kept across a refresh: rows already shown do not rise in again.
                val seen = remember(model) { mutableSetOf<Any>() }
                val configuration = LocalConfiguration.current
                val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                // Full width, at most 60 % of the height (landscape).
                val top = minOf(configuration.screenHeightDp * 0.6f, configuration.screenWidthDp * 1.1f).dp
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize().testTag("home"),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    if (featuredTop) {
                        item(key = Slots.FEATURED) {
                            Column {
                                FeaturedTop(
                                    featuring,
                                    top,
                                    compact = landscape,
                                    onPlay = { title -> model.play(title, play, open) },
                                    onMore = { title -> open(title.page()) },
                                ) { TopRow(title = false, menu) }
                                // A new version of the app (#242): under the picture, above the rows.
                                UpdateOnHome(PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp))
                            }
                        }
                    }
                    item(key = "libraries") {
                        Libraries(state.value.libraries, state.value.collections, model.discover, { open(Page.Collections) }, { open(Page.Discover) }) {
                            open(Page.Shelf(it))
                        }
                    }
                    // A row by its name (a library by its id: two libraries may share a name).
                    itemsIndexed(if (featuredTop) rows.drop(1) else rows, key = { _, row -> row.key }) { at, row ->
                        Appearing(row.key, at, seen, Modifier.animateItem()) {
                            when {
                                row.featured -> FeaturedCard(row.heading, featuring) { title -> open(title.page()) }
                                row.key == Slots.PLAYLISTS -> PlaylistsRow(row, open) { open(row.seeAll) }
                                row.wide -> WideRow(row, open, { card -> model.resume(card, play, open) }) { open(row.seeAll) }
                                else -> ShelfRow(row, open) { open(row.seeAll) }
                            }
                        }
                    }
                    // Rows hidden by the viewer are not an empty server.
                    if (rows.isEmpty() && model.slots.any { it.shown }) {
                        item(key = "empty") { Quiet("Nothing here yet. Films and series added to the server show here.") }
                    }
                    // Always there, every row hidden or not.
                    item(key = "edit-home") { EditHomeLine { model.editing = true } }
                }
            }
        }
    }
}

/** The mark and the menu; the page's name beside them when no picture is under them. */
@Composable
private fun TopRow(title: Boolean, menu: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(painterResource(R.drawable.mark), contentDescription = "Bobine", Modifier.size(28.dp).landingMark())
        Spacer(Modifier.width(12.dp))
        if (title) {
            Text("Home", color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        } else {
            Spacer(Modifier.weight(1f))
        }
        menu()
    }
}

/** The page a featured title's More info opens. */
private fun Featured.page(): Page = when (opens) {
    Opens.Film -> Page.Film(id)
    Opens.Series -> Page.Series(id)
}

/** The menu: the Downloads ([onDownloads], #294), Open a file, Settings, Sign out. */
@Composable
private fun Menu(account: Account, onDownloads: (() -> Unit)?, onOpenFile: () -> Unit, onSettings: () -> Unit, onSignOut: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("menu")) {
            Icon(Icons.More, contentDescription = "More", tint = Cream)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Raised) {
            Text(
                "${account.userName} on ${account.serverName}",
                color = Muted,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (onDownloads != null) {
                DropdownMenuItem(
                    text = { Text("Downloads", color = Cream) },
                    onClick = { open = false; onDownloads() },
                    modifier = Modifier.testTag("menu-downloads"),
                )
            }
            DropdownMenuItem(text = { Text("Open a file", color = Cream) }, onClick = { open = false; onOpenFile() })
            DropdownMenuItem(
                text = { Text("Settings", color = Cream) },
                onClick = { open = false; onSettings() },
                modifier = Modifier.testTag("settings-menu"),
            )
            DropdownMenuItem(
                text = { Text("Sign out", color = Cream) },
                onClick = { open = false; onSignOut() },
                modifier = Modifier.testTag("sign-out"),
            )
        }
    }
}

/**
 * The libraries as pills: each opens its page; then Collections, when the server has some, and
 * Discover once Seerr is set up (#246). The Favorites are in the bar (#238).
 */
@Composable
private fun Libraries(
    libraries: List<Library>,
    collections: Boolean,
    discover: Boolean,
    onCollections: () -> Unit,
    onDiscover: () -> Unit,
    onOpen: (Library) -> Unit,
) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(libraries, key = { it.id }) { library ->
            Pill(library.name, selected = false, Modifier.testTag("library-${library.name}")) { onOpen(library) }
        }
        if (collections) {
            item(key = "collections") { Pill("Collections", selected = false, Modifier.testTag("collections"), onClick = onCollections) }
        }
        if (discover) {
            item(key = "discover") { Pill("Discover", selected = false, Modifier.testTag("discover"), onClick = onDiscover) }
        }
    }
}

/** A row of the Home: its heading, See all, its posters sideways. */
@Composable
private fun ShelfRow(row: HomeRow, open: (Page) -> Unit, seeAll: () -> Unit) {
    Column(Modifier.testTag("row-${row.key}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowHeading(row.heading, seeAll)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.cards, key = { it.key }) { card ->
                PosterCard(card, Modifier.width(POSTER_WIDTH).animateItem(), hearts = row.hearts) { open(row.page(card)) }
            }
        }
    }
}

/** The playlists (#294): the ten made last, See all opening every one. */
@Composable
private fun PlaylistsRow(row: HomeRow, open: (Page) -> Unit, seeAll: () -> Unit) {
    Column(Modifier.testTag("row-${row.key}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowHeading(row.heading, seeAll)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.playlists, key = { it.id }) { playlist ->
                PlaylistTile(playlist, Modifier.width(POSTER_WIDTH).animateItem()) { open(Page.Playlist(playlist.id, playlist.name)) }
            }
        }
    }
}

/** A row's heading, and See all when it has one. */
@Composable
private fun RowHeading(heading: String, seeAll: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(heading, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (seeAll != null) {
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = seeAll).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("See all", color = Muted, fontSize = 13.sp)
                Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(14.dp))
            }
        }
    }
}

/** Continue watching (#284): wide cards, the titles in progress first. */
@Composable
private fun WideRow(row: HomeRow, open: (Page) -> Unit, resume: (Card) -> Unit, seeAll: () -> Unit) {
    Column(Modifier.testTag("row-${row.key}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowHeading(row.heading, seeAll)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.cards, key = { it.key }) { card ->
                WideCard(card, Modifier.width(WIDE_WIDTH).animateItem(), onPlay = { resume(card) }) { open(card.page()) }
            }
        }
    }
}

/**
 * A title in progress, wide: an episode's still or a film's backdrop, a round play button, its
 * progress; its title, then what is left of it. The button plays from where the viewer stopped;
 * a tap elsewhere opens the title's page (#294), a long press anywhere its actions ([PosterSheet]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WideCard(card: Card, modifier: Modifier, onPlay: () -> Unit, onOpen: () -> Unit) {
    val marks = LocalMarks.current
    var acting by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val playlists = LocalPlaylists.current
    if (acting && marks != null) {
        PosterSheet(card, marks, onOpen, onAddToPlaylist = playlists?.let { { adding = true } }) { acting = false }
    }
    // An episode's card is keyed by the episode: the episode goes in, not its series.
    if (adding) AddToPlaylistSheet(card.title, card.key, series = card.opens == Opens.Series && card.key == card.id) { adding = false }
    val actions: (() -> Unit)? = marks?.let { { acting = true } }
    // A title watched before and started again shows its progress and what is left (#286), until
    // a press here marks it either way.
    val progress = marks.progress(card)
    Column(modifier.testTag("wide-${card.key}")) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).border(1.dp, Line, RoundedCornerShape(8.dp))
                .combinedClickable(onLongClick = actions, onClick = onOpen)
                // Named by its title, so that its heart is said with it (#327).
                .semantics { contentDescription = card.title }
                .testTag("wide-picture-${card.key}"),
        ) {
            ServerImage(card.wide ?: card.poster, Images.STILL, Modifier.fillMaxSize())
            if (card.wide == null && card.poster == null) Initial(card.title)
            // A thumb's size, so that it reads as the one thing here that plays.
            Box(
                Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(Ink.copy(alpha = 0.6f))
                    .combinedClickable(role = Role.Button, onLongClick = actions, onClick = onPlay)
                    .semantics { contentDescription = "Play ${card.title}" }
                    .testTag("wide-play-${card.key}"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Play, contentDescription = null, tint = Cream, modifier = Modifier.size(22.dp)) }
            progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
            if (marks.favourite(card)) FavoriteHeart(Modifier.align(Alignment.TopEnd))
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).combinedClickable(onLongClick = actions, onClick = onOpen)
                .padding(top = 7.dp, bottom = 2.dp).testTag("wide-title-${card.key}"),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(card.title, color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (card.left?.takeIf { progress != null } ?: card.caption)?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/**
 * The featured picture shown lower than the top (#284): a card under its heading, the titles
 * turning in it as on top, or with a sideways swipe; a tap opens the title's page.
 */
@Composable
private fun FeaturedCard(heading: String, featuring: Featuring, onOpen: (Featured) -> Unit) {
    val shown = featuring.shown ?: return
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    var dragged by remember { mutableFloatStateOf(0f) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowHeading(heading, seeAll = null)
        Box(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))
                .border(1.dp, Line, RoundedCornerShape(12.dp))
                .pointerInput(featuring) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragged = 0f },
                        onDragEnd = { if (dragged < -threshold) featuring.next() else if (dragged > threshold) featuring.previous() },
                    ) { change, amount ->
                        change.consume()
                        dragged += amount
                    }
                }
                .clickable { onOpen(shown) }
                .testTag("featured-card"),
        ) {
            Crossfade(shown, Modifier.matchParentSize(), animationSpec = tween(700), label = "featured-card") { title ->
                Box(Modifier.fillMaxSize()) {
                    ServerImage(title.backdrop, Images.BACKDROP, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Ink.copy(alpha = 0.85f))))
                    Column(Modifier.align(Alignment.BottomStart).padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(title.title, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (title.facts.isNotEmpty()) {
                            Text(title.facts.joinToString(" · "), color = Cream.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** Edit Home, at the bottom of the Home: it opens the sheet that moves and hides the rows. */
@Composable
private fun EditHomeLine(onEdit: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 16.dp).fillMaxWidth()
            .drawBehind {
                drawLine(Line, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx())
                drawLine(Line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            }
            .clickable(onClick = onEdit).padding(vertical = 12.dp).testTag("edit-home"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Edit, contentDescription = null, tint = Cream, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text("Edit Home", color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text("Move or hide rows", color = Muted, fontSize = 13.sp)
        }
        Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
    }
}

private val POSTER_WIDTH = 118.dp

/** A card of Continue watching: 16:9, two of them and a bit on a narrow phone. */
private val WIDE_WIDTH = 214.dp

/** Rows of grey posters breathing while the Home comes. */
@Composable
private fun LoadingRows() {
    val breathing = rememberInfiniteTransition(label = "loading")
    val alpha by breathing.animateFloat(0.35f, 0.8f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "alpha")
    Column(Modifier.fillMaxSize().padding(16.dp).alpha(alpha), verticalArrangement = Arrangement.spacedBy(24.dp)) {
        repeat(3) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(140.dp).height(16.dp).clip(RoundedCornerShape(4.dp)).background(Raised))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    repeat(4) { Box(Modifier.width(POSTER_WIDTH).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Raised)) }
                }
            }
        }
    }
}
