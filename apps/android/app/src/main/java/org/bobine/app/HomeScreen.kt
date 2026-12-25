package org.bobine.app

import android.content.res.Configuration
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import org.bobine.core.Card
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import org.bobine.core.Account
import org.bobine.core.Featured
import org.bobine.core.Library
import org.bobine.core.LibraryKind
import org.bobine.core.Opens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
        homeRows(home, marks, model.slots, model.myList, featured = featuring.shown != null, playlists = model.playlists, watchlist = model.watchlist)
    }.orEmpty()
    // While the Home comes, the rows the viewer's order says it shows (#323).
    val waited = waitedRows(model.layout, model.hasWatchlist)
    // The featured picture first: under the status bar, the mark and the menu over it, as before
    // (#238); lower, a card among the rows.
    val featuredTop = if (state == Load.Loading) waited.firstOrNull() == Slots.FEATURED else rows.firstOrNull()?.featured == true
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Full width, at most 60 % of the height (landscape).
    val top = minOf(configuration.screenHeightDp * 0.6f, configuration.screenWidthDp * 1.1f).dp
    // The titles turn while their picture is seen: the Home on the screen (composed), the app in
    // front, the picture in the list's sight.
    val resumed = lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val inSight by remember(list) { derivedStateOf { list.layoutInfo.visibleItemsInfo.any { it.key == Slots.FEATURED } } }
    SideEffect { featuring.seen = rows.any { it.featured } && resumed && inSight }
    DisposableEffect(featuring) { onDispose { featuring.seen = false } }
    LaunchedEffect(featuring) { featuring.turn() }
    val play = LocalPlay.current
    // The Downloads only when the phone can keep some.
    val downloads = LocalDownloads.current
    val menu: @Composable () -> Unit = { Menu(account, downloads, { open(Page.Downloads) }, onOpenFile, { open(Page.Settings) }, onSignOut) }
    if (model.editing) EditHomeSheet(model) { model.editing = false }
    Column(Modifier.fillMaxSize().background(Ink)) {
        // No featured picture on top: the rows start at the top, under the mark, as before (#238).
        if (!featuredTop) {
            TopRow(title = true, menu)
        }
        // The Home enters as the other pages do (#300).
        Arriving(state) { shown ->
            when (shown) {
                Load.Loading -> LoadingRows(waited, featuredTop, top) { TopRow(title = false, menu) }
                is Load.Failed -> Failure(shown) { model.load() }
                is Load.Ready -> HomePull(
                    pulled = model.pulled,
                    underBars = featuredTop,
                    onRefresh = { model.refresh(pull = true) },
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // Kept across a refresh: rows already shown do not rise in again.
                    val seen = remember(model) { mutableSetOf<Any>() }
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize().testTag("home"),
                        // Room for the update's strip while it floats over the Home (#343).
                        contentPadding = PaddingValues(bottom = 24.dp + LocalUpdateRoom.current),
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        if (featuredTop) {
                            item(key = Slots.FEATURED) {
                                FeaturedTop(
                                    featuring,
                                    top,
                                    compact = landscape,
                                    onPlay = { title -> model.play(title, play, open) },
                                    onMore = { title -> open(title.page()) },
                                ) { TopRow(title = false, menu) }
                            }
                        }
                        item(key = "libraries") {
                            Libraries(shown.value.libraries, shown.value.collections, model.discover, { open(Page.Collections) }, { open(Page.Discover) }) {
                                open(Page.Shelf(it))
                            }
                        }
                        // A row by its name (a library by its id: two libraries may share a name).
                        itemsIndexed(if (featuredTop) rows.drop(1) else rows, key = { _, row -> row.key }) { at, row ->
                            Appearing(row.key, at, seen, Modifier.animateItem()) {
                                when {
                                    row.featured -> FeaturedCard(row.heading, featuring) { title -> open(title.page()) }
                                    row.key == Slots.PLAYLISTS -> PlaylistsRow(row, open) { open(row.seeAll) }
                                    row.key == Slots.WATCHLIST -> WatchlistTile(row.watchlist) { open(Page.Watchlist) }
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

/**
 * The menu (#384), a card: the account, then the Downloads ([downloads], #294) with how many are
 * still to come, Open a file, Settings, and Sign out under a line.
 */
@Composable
private fun Menu(
    account: Account,
    downloads: Downloads?,
    onDownloads: () -> Unit,
    onOpenFile: () -> Unit,
    onSettings: () -> Unit,
    onSignOut: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    // Read from the downloads kept on the phone each time the menu opens, off the main thread:
    // never at each frame.
    var coming by remember { mutableIntStateOf(0) }
    LaunchedEffect(open, downloads) {
        if (open && downloads != null) coming = withContext(Dispatchers.IO) { runCatching { toCome(downloads.page().rows) }.getOrDefault(0) }
    }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("menu")) {
            Icon(Icons.More, contentDescription = "More", tint = Cream)
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.width(264.dp),
            shape = RoundedCornerShape(20.dp),
            containerColor = Raised,
            border = BorderStroke(1.dp, Line),
        ) {
            MenuAccount(account)
            MenuRule()
            if (downloads != null) {
                MenuLine("Downloads", Icons.Download, Modifier.testTag("menu-downloads"), coming = coming) { open = false; onDownloads() }
            }
            MenuLine("Open a file", Icons.Folder) { open = false; onOpenFile() }
            MenuLine("Settings", Icons.Settings, Modifier.testTag("settings-menu")) { open = false; onSettings() }
            MenuRule()
            MenuLine("Sign out", Icons.SignOut, Modifier.testTag("sign-out"), ink = SIGN_OUT_INK) { open = false; onSignOut() }
        }
    }
}

/** The menu's account: the user's letter in the brand's red, their name, the server under it. */
@Composable
private fun MenuAccount(account: Account) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // A mark of 40 dp, its letter at a size of its own: the name beside it follows the font.
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(Danger).testTag("menu-initial").clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            val letter = initial(account.userName)
            if (letter != null) {
                Text(letter, color = Ink, fontSize = (17 / LocalDensity.current.fontScale).sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            } else {
                Icon(Icons.Person, contentDescription = null, tint = Ink, modifier = Modifier.size(22.dp))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(account.userName, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(account.serverName, color = Muted, fontSize = 13.sp)
        }
    }
}

/** The line between the menu's parts. */
@Composable
private fun MenuRule() {
    Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Line))
}

/** A line of the menu: its icon, its [label], and how many downloads are [coming] when some are. */
@Composable
private fun MenuLine(label: String, icon: ImageVector, modifier: Modifier = Modifier, ink: Color = Cream, coming: Int = 0, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(21.dp))
        Text(label, color = ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (coming > 0) {
            Box(
                Modifier.clip(CircleShape).background(Cream).testTag("downloads-to-come")
                    .clearAndSetSemantics { contentDescription = "$coming to come" }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("$coming", color = Ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** A library's tile, Collections' or Discover's: its [name] under its [icon]; [tag] for the tests. */
private class Tile(val key: String, val name: String, val icon: ImageVector, val tag: String, val onClick: () -> Unit)

/**
 * The libraries as tiles (#384): each opens its page; then Collections, when the server has some,
 * and Discover once Seerr is set up (#246). The Favorites are in the bar (#238).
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
    val tiles = libraries.map { library ->
        val icon = when (library.kind) {
            LibraryKind.Films -> Icons.Movie
            LibraryKind.Series -> Icons.Television
        }
        Tile(library.id, library.name, icon, "library-${library.name}") { onOpen(library) }
    } + listOfNotNull(
        Tile("collections", "Collections", Icons.Stack, "collections", onCollections).takeIf { collections },
        Tile("discover", "Discover", Icons.Compass, "discover", onDiscover).takeIf { discover },
    )
    if (tiles.isEmpty()) return
    TileStrip(tiles.map { it.name }) { width ->
        itemsOnce(tiles, { it.key }) { tile ->
            LibraryTileShape(width, Modifier.clickable(role = Role.Button, onClick = tile.onClick).testTag(tile.tag)) {
                Icon(tile.icon, contentDescription = null, tint = Cream, modifier = Modifier.size(TILE_ICON))
                TileName(tile.name, Cream)
            }
        }
    }
}

/**
 * The tiles named [names] sideways, and their placeholders (#323), each as wide as [tileRow] says
 * from the room and the widest name at the font shown; the row scrolls only when they pass the room.
 */
@Composable
private fun TileStrip(names: List<String>, placeholder: Boolean = false, tiles: LazyListScope.(Dp) -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // A pixel of room more than the name measured: a width rounded down never cuts it.
    val widest = remember(names, measurer, density) {
        with(density) { names.maxOf { measurer.measure(it, TILE_NAME_STYLE, maxLines = 1, softWrap = false).size.width }.toDp() + 1.dp }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val row = tileRow(maxWidth - 32.dp, names.size, widest)
        LazyRow(
            modifier = Modifier.testTag(if (placeholder) "libraries-placeholder" else "libraries"),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(TILE_GAP),
            userScrollEnabled = !placeholder && row.scrolls,
        ) { tiles(row.width) }
    }
}

/** A tile's shape, [width] wide: a raised ground with round corners, [content] in a column. */
@Composable
private fun LibraryTileShape(width: Dp, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.width(width).heightIn(min = 74.dp).clip(TILE_SHAPE).background(Raised).border(1.dp, Line, TILE_SHAPE)
            .then(modifier).padding(horizontal = TILE_PADDING, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        content = content,
    )
}

/** A tile's name on one line, whole: the tile is as wide as its row's widest name. */
@Composable
private fun TileName(name: String, ink: Color) {
    Text(name, color = ink, style = TILE_NAME_STYLE, maxLines = 1, softWrap = false)
}

/** A tile on its way (#323): the shape of [name]'s tile, no words, nothing TalkBack or a test reads. */
@Composable
private fun TilePlaceholder(name: String, width: Dp) {
    LibraryTileShape(width, Modifier.testTag("library-placeholder").clearAndSetSemantics {}) {
        Box(Modifier.size(TILE_ICON))
        TileName(name, Color.Transparent)
    }
}

/**
 * A row of the Home, and of its placeholders (#323): its heading ([RowHeading]), its [cards]
 * sideways, cut by the screen's edge.
 */
@Composable
private fun RowFrame(modifier: Modifier, heading: String?, seeAll: (() -> Unit)?, scrolls: Boolean = true, cards: LazyListScope.() -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowHeading(heading, seeAll)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            userScrollEnabled = scrolls,
            content = cards,
        )
    }
}

/** A row of the Home: its heading, See all, its posters sideways. */
@Composable
private fun ShelfRow(row: HomeRow, open: (Page) -> Unit, seeAll: () -> Unit) {
    RowFrame(Modifier.testTag("row-${row.key}"), row.heading, seeAll) {
        itemsOnce(row.cards, { it.key }) { card ->
            PosterCard(card, Modifier.width(POSTER_WIDTH).animateItem().testTag("poster-${card.key}"), hearts = row.hearts) { open(row.page(card)) }
        }
    }
}

/** The playlists (#294): the ten made last, See all opening every one. */
@Composable
private fun PlaylistsRow(row: HomeRow, open: (Page) -> Unit, seeAll: () -> Unit) {
    RowFrame(Modifier.testTag("row-${row.key}"), row.heading, seeAll) {
        itemsOnce(row.playlists, { it.id }) { playlist ->
            PlaylistTile(playlist, Modifier.width(POSTER_WIDTH).animateItem()) { open(Page.Playlist(playlist.id, playlist.name)) }
        }
    }
}

/**
 * A row's heading, and See all when it has one; with no [heading], its placeholder (#323): a bar
 * where the words go, and the room See all takes, at their heights whatever the font's size.
 */
@Composable
private fun RowHeading(heading: String?, seeAll: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (heading != null) {
            Text(heading, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        } else {
            Box(Modifier.weight(1f)) {
                Text(
                    " ",
                    color = Color.Transparent,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(140.dp).clip(RoundedCornerShape(6.dp)).background(Raised),
                )
            }
        }
        if (seeAll != null) {
            val chip = if (heading != null) Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = seeAll) else Modifier.alpha(0f).clearAndSetSemantics {}
            Row(
                chip.padding(horizontal = 8.dp, vertical = 6.dp),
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
    RowFrame(Modifier.testTag("row-${row.key}"), row.heading, seeAll) {
        itemsOnce(row.cards, { it.key }) { card ->
            WideCard(card, Modifier.width(WIDE_WIDTH).animateItem(), onPlay = { resume(card) }) { open(card.page()) }
        }
    }
}

/**
 * A wide card's shape: its picture 16:9 ([picture] added to it, [content] in it), then its [lines]
 * ([text] added to them). A card and its placeholder (#323) are this one shape.
 */
@Composable
private fun WideShape(
    modifier: Modifier,
    picture: Modifier,
    text: Modifier = Modifier,
    lines: @Composable ColumnScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    Column(modifier) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).border(1.dp, Line, RoundedCornerShape(8.dp)).then(picture),
            content = content,
        )
        Column(Modifier.fillMaxWidth().then(text).padding(top = 7.dp, bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(1.dp), content = lines)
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
    WideShape(
        modifier.testTag("wide-${card.key}"),
        picture = Modifier.combinedClickable(onLongClick = actions, onClick = onOpen)
            // Named by its title, so that its heart is said with it (#327).
            .semantics { contentDescription = card.title }
            .testTag("wide-picture-${card.key}"),
        text = Modifier.clip(RoundedCornerShape(6.dp)).combinedClickable(onLongClick = actions, onClick = onOpen).testTag("wide-title-${card.key}"),
        lines = {
            CardTitle(card.title)
            (card.left?.takeIf { progress != null } ?: card.caption)?.let { CardCaption(it) }
        },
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
        PictureMarks(heart = marks.favourite(card), bookmark = marks.inWatchlist(card), Modifier.align(Alignment.TopEnd))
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
            Modifier.featuredCard().border(1.dp, Line, RoundedCornerShape(12.dp))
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

/** The featured picture's card among the rows, and its placeholder's (#323). */
private fun Modifier.featuredCard() = padding(horizontal = 16.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))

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

/**
 * The rows the Home shows while it comes (#323), as far as the phone knows them before the server
 * answers: the viewer's order and what they hid ([layout]), the libraries it names (by their id
 * alone: their names come with the server); never ordered, the Home's own rows, no library yet;
 * the [watchlist]'s tile when the Home has one (#338).
 */
internal fun waitedRows(layout: HomeLayout?, watchlist: Boolean = false): List<String> {
    val library = Slots.library("")
    val libraries = layout?.order.orEmpty().filter { it.startsWith(library) }.map { Library(it.removePrefix(library), "", LibraryKind.Films) }
    return homeSlots(layout, libraries, watchlist).filter { it.shown }.map { it.key }
}

private val POSTER_WIDTH = 118.dp

/** A card of Continue watching: 16:9, two of them and a bit on a narrow phone. */
private val WIDE_WIDTH = 214.dp

/** The tiles' placeholders: a server's usual libraries. */
private val WAITED_TILES = listOf("Films", "Series")

private val TILE_SHAPE = RoundedCornerShape(14.dp)
private val TILE_ICON = 25.dp
private val TILE_GAP = 8.dp
private val TILE_PADDING = 4.dp

/** The narrowest a tile reads at, however short its name. */
private val TILE_MIN = 64.dp

/** The most tiles that share the room; more keep their readable width and scroll. */
private const val SHARED_TILES = 4

/** The style a tile's name is measured and drawn in, whole: the theme's would space its letters. */
private val TILE_NAME_STYLE = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Medium)

/** Cards enough for a row to go past the widest screen's edge. */
private const val CARDS = 10

/**
 * The Home on its way (#323), in the shape of the viewer's own: the featured picture when it is
 * on top ([featuredTop], [top] high, the mark and the menu [over] it, then the new version's card),
 * the libraries' tiles, then each of [rows] in its order, with the real rows' sizes, gaps and margins, each
 * cut by the screen's edge as they are. Each shows once the Home waited for it ([Placeholders]).
 */
@Composable
private fun LoadingRows(rows: List<String>, featuredTop: Boolean, top: Dp, over: @Composable () -> Unit) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("home-placeholders"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        userScrollEnabled = false,
    ) {
        if (featuredTop) {
            item(key = Slots.FEATURED) {
                Box(Modifier.fillMaxWidth().height(top).testTag("featured-placeholder")) {
                    Placeholders(Modifier.matchParentSize()) { Box(Modifier.fillMaxSize().background(Raised)) }
                    over()
                }
            }
        }
        item(key = "libraries") {
            Placeholders { TileStrip(WAITED_TILES, placeholder = true) { width -> items(WAITED_TILES) { TilePlaceholder(it, width) } } }
        }
        items(if (featuredTop) rows.drop(1) else rows, key = { it }) { key ->
            Placeholders { RowPlaceholder(key) }
        }
    }
}

/** The placeholder of the row [key]: its heading, its cards, wide for Continue watching. */
@Composable
private fun RowPlaceholder(key: String) {
    val tag = Modifier.testTag("placeholder-row-$key")
    // The watchlist's tile (#338): its own placeholder, already breathing with the rows'.
    if (key == Slots.WATCHLIST) {
        Box(tag) { WatchlistTilePlaceholder() }
        return
    }
    if (key == Slots.FEATURED) {
        Column(tag, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RowHeading(null, seeAll = null)
            Box(Modifier.featuredCard().background(Raised))
        }
        return
    }
    RowFrame(tag, heading = null, seeAll = {}, scrolls = false) {
        items(CARDS) {
            val lines: @Composable ColumnScope.() -> Unit = {
                CardTitle(null)
                CardCaption(null)
            }
            if (key == Slots.CONTINUE_WATCHING) {
                WideShape(
                    Modifier.width(WIDE_WIDTH).testTag("home-placeholder-card"),
                    picture = Modifier.background(Raised).testTag("home-placeholder-wide"),
                    lines = lines,
                ) {}
            } else {
                PosterShape(
                    Modifier.width(POSTER_WIDTH).testTag("home-placeholder-card"),
                    picture = Modifier.background(Raised).testTag("home-placeholder-poster"),
                    lines = lines,
                ) {}
            }
        }
    }
}

/** How the libraries' tiles lie (#384): each one's [width], and whether their row [scrolls]. */
internal data class TileRow(val width: Dp, val scrolls: Boolean)

/**
 * The tiles' width in [room] (the screen less its margins), for [count] tiles whose widest name is
 * [widest] wide at the font shown: four or fewer share the room while each stays readable; else
 * each takes the readable width, and the row scrolls when they pass the room.
 */
internal fun tileRow(room: Dp, count: Int, widest: Dp): TileRow {
    val readable = maxOf(TILE_MIN, widest + TILE_PADDING * 2)
    val shared = (room - TILE_GAP * (count - 1)) / count
    val width = if (count <= SHARED_TILES && shared >= readable) shared else readable
    return TileRow(width, scrolls = width > shared)
}

/** The letter of the menu's account: the name's first character in capitals; none for no name. */
internal fun initial(name: String): String? {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return null
    return String(Character.toChars(trimmed.codePointAt(0))).uppercase()
}

/** The downloads still to come, as the Downloads page shows them unfinished: waiting, downloading or paused. */
internal fun toCome(rows: List<DownloadRow>): Int = rows.count {
    it.state == DownloadState.Queued || it.state == DownloadState.Downloading || it.state is DownloadState.Paused
}

/** Sign out's red, the brand's, which reads on the menu's ground (4.8:1 on [Raised]). */
internal val SIGN_OUT_INK = Danger
