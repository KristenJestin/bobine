package org.bobine.app

import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.EpisodeRow
import org.bobine.core.Version
import org.bobine.core.FilmPage
import org.bobine.core.Library
import org.bobine.core.LibraryKind
import org.bobine.core.Opens
import org.bobine.core.Person
import org.bobine.core.SeriesPage

/** A page of the browser: what the back stack holds. */
sealed interface Page {
    data object Home : Page

    /** A library's grid, by title, or the [newest] first (Recently added's See all). */
    data class Shelf(val library: Library, val newest: Boolean = false) : Page

    /** A row's See all, when the row is its own list (Continue watching, Next up). */
    data class All(val row: Row) : Page

    data class Film(val id: String) : Page

    data class Series(val id: String, val season: String? = null) : Page

    data object Search : Page
}

/** A page on the stack, with its model and where it was scrolled, kept while it is under another. */
private class Entry(val page: Page, val model: Any?) {
    val list = LazyListState()
    val grid = LazyGridState()
    val scroll = ScrollState(0)
}

/** Says the session ended: the server no longer accepts the token. */
private val LocalSignedOut = compositionLocalOf<(String) -> Unit> { {} }

/** Plays a film or an episode of the server: the player opens over the page, which stays as it was. */
private val LocalPlay = compositionLocalOf<(PlayRequest) -> Unit> { {} }

private fun model(page: Page, core: BobineCore, scope: CoroutineScope): Any? = when (page) {
    Page.Home -> HomeModel(core, scope).apply { load() }
    is Page.Shelf -> LibraryModel(core, page.library, scope, newest = page.newest).apply { more() }
    is Page.All -> RowModel(core, page.row, scope).apply { load() }
    is Page.Film -> FilmModel(core, page.id, scope).apply { load() }
    is Page.Series -> SeriesModel(core, page.id, scope, opening = page.season).apply { load() }
    Page.Search -> SearchModel(core, scope)
}

/**
 * Signed in: the Home, and what it opens, each page sliding over the one it came from and back.
 * The phone's back gesture goes back a page.
 */
@Composable
fun Browser(
    core: BobineCore,
    account: Account,
    onOpenFile: () -> Unit,
    onSignOut: () -> Unit,
    onSignedOut: (String) -> Unit,
    onPlay: (PlayRequest) -> Unit = {},
    /** How many times the player closed: the page shown is asked again after each. */
    played: Int = 0,
    /** A notification of new episodes tapped, until it is opened ([onTapped]). */
    tap: EpisodesTap? = null,
    onTapped: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val images = remember(core) { Images(core, context.cacheDir) }
    // The pages outlive the activity (the system closing the app, a change of font size or
    // language) in its saved state, under a key of their own: ids and titles, nothing else.
    val registry = (context as? SavedStateRegistryOwner)?.savedStateRegistry
    val pages = remember {
        val saved = registry?.takeIf { it.isRestored }?.consumeRestoredStateForKey(SAVED_PAGES)
        BackStack(Entry(Page.Home, model(Page.Home, core, scope))).apply {
            pagesOf(saved).filter { it != Page.Home }.forEach { push(Entry(it, model(it, core, scope))) }
        }
    }
    DisposableEffect(registry) {
        registry?.unregisterSavedStateProvider(SAVED_PAGES)
        registry?.registerSavedStateProvider(SAVED_PAGES) { saved(pages.entries.map { it.page }) }
        onDispose { registry?.unregisterSavedStateProvider(SAVED_PAGES) }
    }
    val open: (Page) -> Unit = { page ->
        // A double tap on a poster opens its page once.
        if (pages.entries.last().page != page) pages.push(Entry(page, model(page, core, scope)))
    }
    BackHandler(enabled = pages.entries.size > 1) { pages.back() }
    // The series on the season of its new episode, for the account it was told to only.
    LaunchedEffect(tap) {
        if (tap == null) return@LaunchedEffect
        tap.page(withContext(Dispatchers.IO) { core.accountKey() })?.let(open)
        onTapped()
    }
    // Back from the player: the progress and the watched mark are the server's again.
    LaunchedEffect(played) {
        if (played > 0) {
            when (val model = pages.entries.last().model) {
                is FilmModel -> model.refresh()
                is SeriesModel -> model.refresh()
            }
        }
    }
    CompositionLocalProvider(LocalImages provides images, LocalSignedOut provides onSignedOut, LocalPlay provides onPlay) {
        AnimatedContent(
            targetState = pages.entries,
            transitionSpec = {
                if (targetState.size >= initialState.size) {
                    (slideInHorizontally(tween(320)) { it / 3 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { -it / 8 } + fadeOut(tween(220)))
                } else {
                    (slideInHorizontally(tween(320)) { -it / 8 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { it / 3 } + fadeOut(tween(220)))
                }
            },
            contentKey = { it.last() },
            label = "pages",
            // In landscape the navigation bar and a camera's cutout sit on a side: the pages keep
            // clear of them, their ground under.
            modifier = Modifier.fillMaxSize().background(Ink)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) { now ->
            val entry = now.last()
            val back = { pages.back(from = entry) }
            when (val page = entry.page) {
                Page.Home -> HomeScreen(entry.model as HomeModel, entry.list, account, open, onOpenFile, onSignOut)
                is Page.Shelf -> LibraryScreen(entry.model as LibraryModel, entry.grid, open, back)
                is Page.All -> CardsScreen(entry.model as RowModel, entry.grid, open, back)
                is Page.Film -> FilmScreen(entry.model as FilmModel, entry.scroll, back)
                is Page.Series -> SeriesScreen(entry.model as SeriesModel, entry.list, back)
                Page.Search -> (entry.model as SearchModel).let { SearchScreen(it, it.grid, open, back) }
            }
        }
    }
}

private const val SAVED_PAGES = "org.bobine.app.pages"

/** The pages as the saved state keeps them: ids and titles, never a token or an address. */
private fun saved(pages: List<Page>): Bundle = Bundle().apply {
    putParcelableArrayList(
        "pages",
        ArrayList(
            pages.map { page ->
                when (page) {
                    Page.Home -> bundleOf("page" to "home")
                    is Page.Shelf -> bundleOf(
                        "page" to "shelf",
                        "id" to page.library.id,
                        "name" to page.library.name,
                        "kind" to page.library.kind.name,
                        "newest" to page.newest,
                    )
                    is Page.All -> bundleOf("page" to "all", "row" to page.row.name)
                    is Page.Film -> bundleOf("page" to "film", "id" to page.id)
                    is Page.Series -> bundleOf("page" to "series", "id" to page.id, "season" to page.season)
                    Page.Search -> bundleOf("page" to "search")
                }
            },
        ),
    )
}

/** The pages [saved] kept; what cannot be read again is left out. */
private fun pagesOf(saved: Bundle?): List<Page> =
    saved?.let { BundleCompat.getParcelableArrayList(it, "pages", Bundle::class.java) }.orEmpty().mapNotNull { page ->
        runCatching {
            when (page.getString("page")) {
                "home" -> Page.Home
                "shelf" -> Page.Shelf(
                    Library(page.getString("id")!!, page.getString("name")!!, LibraryKind.valueOf(page.getString("kind")!!)),
                    page.getBoolean("newest"),
                )
                "all" -> Page.All(Row.valueOf(page.getString("row")!!))
                "film" -> Page.Film(page.getString("id")!!)
                "series" -> Page.Series(page.getString("id")!!, page.getString("season"))
                "search" -> Page.Search
                else -> null
            }
        }.getOrNull()
    }

private fun Card.page(): Page = when (opens) {
    Opens.Film -> Page.Film(id)
    Opens.Series -> Page.Series(id)
}

// The Home.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(
    model: HomeModel,
    list: LazyListState,
    account: Account,
    open: (Page) -> Unit,
    onOpenFile: () -> Unit,
    onSignOut: () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(R.drawable.mark), contentDescription = "Bobine", Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Text("Home", color = Cream, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = { open(Page.Search) }, modifier = Modifier.testTag("search")) {
                Icon(Icons.Search, contentDescription = "Search", tint = Cream)
            }
            Menu(account, onOpenFile, onSignOut)
        }
        // Asked again each time the Home shows anew: back from a page, or the app back from
        // another (the observer is told the activity's state at once, then each change).
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(lifecycle, model) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) model.refresh() }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        when (val state = model.state) {
            Load.Loading -> LoadingRows()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> PullToRefreshBox(
                isRefreshing = model.pulled,
                onRefresh = { model.refresh(pull = true) },
                modifier = Modifier.fillMaxSize(),
            ) {
                val rows = homeRows(state.value)
                // Kept across a refresh: rows already shown do not rise in again.
                val seen = remember(model) { mutableSetOf<Any>() }
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize().testTag("home"),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    item(key = "libraries") { Libraries(state.value.libraries) { open(Page.Shelf(it)) } }
                    // A library's row by its id: two libraries may share a name.
                    itemsIndexed(rows, key = { _, row -> row.library?.id ?: row.heading }) { at, row ->
                        Appearing(row.library?.id ?: row.heading, at, seen, Modifier.animateItem()) {
                            ShelfRow(row, open) { open(row.seeAll) }
                        }
                    }
                    if (rows.isEmpty()) {
                        item(key = "empty") { Quiet("Nothing here yet: the server's libraries are empty.") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Menu(account: Account, onOpenFile: () -> Unit, onSignOut: () -> Unit) {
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
            DropdownMenuItem(text = { Text("Open a file", color = Cream) }, onClick = { open = false; onOpenFile() })
            LocalOpenDownloads.current?.let { go ->
                DropdownMenuItem(text = { Text("Downloads", color = Cream) }, onClick = { open = false; go() }, modifier = Modifier.testTag("downloads-page"))
            }
            DropdownMenuItem(
                text = { Text("Sign out", color = Cream) },
                onClick = { open = false; onSignOut() },
                modifier = Modifier.testTag("sign-out"),
            )
        }
    }
}

/** The libraries, as pills: each opens its grid. */
@Composable
private fun Libraries(libraries: List<Library>, onOpen: (Library) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(libraries, key = { it.id }) { library ->
            Pill(library.name, selected = false, Modifier.testTag("library-${library.name}")) { onOpen(library) }
        }
    }
}

/** A row of the Home: its heading, See all, its posters sideways. */
@Composable
private fun ShelfRow(row: HomeRow, open: (Page) -> Unit, seeAll: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(row.heading, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = seeAll).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("See all", color = Muted, fontSize = 13.sp)
                Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(14.dp))
            }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.cards, key = { it.key }) { card ->
                PosterCard(card, Modifier.width(POSTER_WIDTH).animateItem()) { open(card.page()) }
            }
        }
    }
}

private val POSTER_WIDTH = 118.dp

/** A poster with its title and caption under it, and how far it was watched. */
@Composable
private fun PosterCard(card: Card, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))) {
            ServerImage(card.poster, Images.POSTER, Modifier.fillMaxSize())
            if (card.poster == null) Initial(card.title)
            card.progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(8.dp)) }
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
private fun Progress(done: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Cream.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(done.coerceIn(0f, 1f)).height(3.dp).background(Cream))
    }
}

/**
 * What fades and rises in the first time it shows, the first few a little after the one before.
 * [seen] holds the keys already shown: a row scrolled back into view is there at once.
 */
@Composable
private fun Appearing(key: Any, order: Int, seen: MutableSet<Any>, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shown = remember { MutableTransitionState(!seen.add(key)).apply { targetState = true } }
    val delay = if (order < 6) 60 * order else 0
    AnimatedVisibility(
        visibleState = shown,
        modifier = modifier,
        enter = fadeIn(tween(320, delayMillis = delay)) + slideInVertically(tween(320, delayMillis = delay)) { it / 6 },
    ) { content() }
}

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

/** Why a page could not load, and Try again; the sign-in when the server ended the session. */
@Composable
private fun Failure(failed: Load.Failed, retry: () -> Unit) {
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
private fun Quiet(line: String) {
    Text(line, color = Muted, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().padding(24.dp))
}

@Composable
private fun Pill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ground by animateColorAsState(if (selected) Cream else Raised, tween(200), label = "pill")
    val ink by animateColorAsState(if (selected) Ink else Cream, tween(200), label = "pill-ink")
    Box(
        modifier.clip(CircleShape).background(ground).border(1.dp, Line, CircleShape).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** A page's bar: back, and its title. */
@Composable
private fun Bar(title: String, back: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackButton(back)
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

// A library, a row's See all, the search: grids of posters.

@Composable
private fun PosterGrid(
    cards: List<Card>,
    grid: LazyGridState,
    open: (Page) -> Unit,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit = {},
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = grid,
        modifier = modifier.fillMaxSize().testTag("grid"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(cards, key = { it.key }) { card ->
            PosterCard(card, Modifier.animateItem()) { open(card.page()) }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { footer() }
    }
}

@Composable
private fun LibraryScreen(model: LibraryModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    // The next page is asked while a dozen posters are still ahead.
    LaunchedEffect(model) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (last >= model.cards.size - 12) model.more() }
    }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar(if (model.newest) "Recently added in ${model.library.name}" else model.library.name, back) {
            model.total?.let { Text("$it", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(end = 16.dp)) }
        }
        val failed = model.failure
        when {
            model.cards.isEmpty() && failed != null -> Failure(failed) { model.more() }
            model.cards.isEmpty() && model.total == null -> LoadingGrid()
            model.cards.isEmpty() -> Quiet("This library is empty.")
            else -> PosterGrid(model.cards, grid, open) {
                if (failed != null) Failure(failed) { model.more() }
            }
        }
    }
}

@Composable
private fun LoadingGrid() {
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

@Composable
private fun CardsScreen(model: RowModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar(model.row.heading, back)
        when (val state = model.state) {
            Load.Loading -> LoadingGrid()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> if (state.value.isEmpty()) Quiet("Nothing here any more.") else PosterGrid(state.value, grid, open)
        }
    }
}

@Composable
private fun SearchScreen(model: SearchModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!model.keyboardAsked) {
            model.keyboardAsked = true
            focus.requestFocus()
        }
    }
    // The results end above the keyboard.
    Column(Modifier.fillMaxSize().background(Ink).imePadding()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(back)
            OutlinedTextField(
                value = model.query,
                onValueChange = { model.type(it) },
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("search-field"),
                placeholder = { Text("Films and series", color = Muted) },
                leadingIcon = { Icon(Icons.Search, contentDescription = null, tint = Muted) },
                trailingIcon = {
                    if (model.query.isNotEmpty()) {
                        IconButton(onClick = { model.type("") }) { Icon(Icons.Clear, contentDescription = "Clear", tint = Muted) }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                shape = CircleShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Cream,
                    unfocusedBorderColor = Line,
                    cursorColor = Cream,
                    focusedTextColor = Cream,
                    unfocusedTextColor = Cream,
                ),
            )
        }
        AnimatedContent(model.results, contentKey = { it?.javaClass }, label = "results") { results ->
            when (results) {
                null -> Quiet("Search the server's films and series by their title.")
                Load.Loading -> LoadingGrid()
                is Load.Failed -> Failure(results) { model.type(model.query) }
                is Load.Ready ->
                    if (results.value.isEmpty()) Quiet("Nothing matches “${model.query.trim()}”.") else PosterGrid(results.value, grid, open)
            }
        }
    }
}

// A film's page and a series' page.

/** The top of a title's page: its backdrop fading into the ground, back over it, its poster and title. */
@Composable
private fun Header(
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
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (facts.isNotEmpty()) Text(facts, color = Muted, fontSize = 13.sp)
                    rating?.let {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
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
private fun Section(heading: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(heading, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp))
        content()
    }
}

@Composable
private fun Paragraph(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp, modifier = modifier.padding(horizontal = 16.dp))
}

@Composable
private fun FilmScreen(model: FilmModel, scroll: ScrollState, back: () -> Unit) {
    AnimatedContent(model.state, contentKey = { it.javaClass }, label = "film", modifier = Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> Column { Bar("", back); LoadingGrid() }
            is Load.Failed -> Column { Bar("", back); Failure(state) { model.load() } }
            is Load.Ready -> FilmBody(state.value, model, scroll, back)
        }
    }
}

@Composable
private fun FilmBody(film: FilmPage, model: FilmModel, scroll: ScrollState, back: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp).testTag("film"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Header(film.backdrop, film.poster, film.title, facts(film.year, film.minutes, film.ageRating), film.rating, back)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (film.genres.isNotEmpty()) Text(film.genres.joinToString(", "), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
            film.progress?.let { done ->
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Progress(done, Modifier.width(140.dp))
                    Text("${(done * 100).toInt()}% watched", color = Muted, fontSize = 12.sp)
                }
            }
            if (film.watched) Watched(Modifier.padding(horizontal = 16.dp))
            // Play first, the main action; Download beside it, as on the desktop.
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (film.versions.isNotEmpty()) {
                    val play = LocalPlay.current
                    val version = film.versions[model.version.coerceIn(film.versions.indices)]
                    // Resume or From the start is asked once the server said where the viewer stopped.
                    PlayButton(if (film.progress != null) "Resume" else "Play", Modifier.testTag("play")) {
                        play(PlayRequest(film.id, version.id))
                    }
                }
                if (film.downloadable) DownloadButton(Downloadable(film.id, version = film.versions.getOrNull(model.version)?.id))
            }
            film.overview?.let { Paragraph(it) }
            if (film.directors.isNotEmpty()) {
                Text("Directed by ${film.directors.joinToString(", ")}", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
        if (film.versions.isNotEmpty()) {
            val version = film.versions[model.version.coerceIn(film.versions.indices)]
            if (film.versions.size > 1) {
                Section("Versions") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(film.versions, key = { _, shown -> shown.id }) { at, shown ->
                            Pill(shown.name, selected = at == model.version) { model.version = at }
                        }
                    }
                }
            } else {
                Section("Version") { Paragraph(version.name) }
            }
            AnimatedContent(version, contentKey = { it.id }, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "tracks") { shown ->
                Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Tracks("Audio", shown.audio)
                    Tracks("Subtitles", shown.subtitles.ifEmpty { listOf("None") })
                }
            }
        }
        if (film.cast.isNotEmpty()) Section("Cast") { Cast(film.cast) }
    }
}

/** The page's main action: Play or Resume, the accent's ground, a thumb's height. */
@Composable
internal fun PlayButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Ink),
        contentPadding = PaddingValues(start = 18.dp, end = 22.dp),
    ) {
        Icon(Icons.Play, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Tracks(heading: String, tracks: List<String>) {
    Section(heading) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tracks.forEach { Text(it, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp) }
        }
    }
}

@Composable
internal fun Watched(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Check, contentDescription = null, tint = Cream, modifier = Modifier.size(16.dp))
        Text("Watched", color = Cream, fontSize = 13.sp)
    }
}

@Composable
private fun Cast(cast: List<Person>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // No key: one person may be in the cast twice, an actor who also directed.
        items(cast) { person ->
            Column(Modifier.width(84.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(72.dp).clip(CircleShape).border(1.dp, Line, CircleShape)) {
                    ServerImage(person.photo, Images.PHOTO, Modifier.fillMaxSize())
                    if (person.photo == null) Initial(person.name)
                }
                Text(person.name, color = Cream, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                person.role?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
private fun SeriesScreen(model: SeriesModel, list: LazyListState, back: () -> Unit) {
    AnimatedContent(model.state, contentKey = { it.javaClass }, label = "series", modifier = Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> Column { Bar("", back); LoadingGrid() }
            is Load.Failed -> Column { Bar("", back); Failure(state) { model.load() } }
            is Load.Ready -> SeriesBody(state.value, model, list, back)
        }
    }
}

private fun years(series: SeriesPage): String? = when {
    series.year == null -> null
    series.endYear != null && series.endYear != series.year -> "${series.year}–${series.endYear}"
    else -> "${series.year}"
}

/** `S2 · E1`. */
private fun EpisodeRow.place(): String = listOfNotNull(seasonNumber?.let { "S$it" }, number?.let { "E$it" }).joinToString(" · ")

@Composable
private fun SeriesBody(series: SeriesPage, model: SeriesModel, list: LazyListState, back: () -> Unit) {
    val seen = remember { mutableSetOf<Any>() }
    val play = LocalPlay.current
    // An episode in several versions asks which one plays, as the film page's pills do.
    var choosing by remember { mutableStateOf<EpisodeRow?>(null) }
    val start: (EpisodeRow) -> Unit = { episode ->
        if (episode.versions.size > 1) {
            choosing = episode
        } else {
            play(PlayRequest(episode.id))
        }
    }
    choosing?.let { episode ->
        VersionChoice(episode, onChoose = { version -> choosing = null; play(PlayRequest(episode.id, version.id)) }, onDismiss = { choosing = null })
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().testTag("series"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(series.backdrop, series.poster, series.title, listOfNotNull(years(series), series.ageRating).joinToString(" · "), series.rating, back)
                if (series.genres.isNotEmpty()) Text(series.genres.joinToString(", "), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
                series.overview?.let { Paragraph(it) }
            }
        }
        series.next?.let { next ->
            item(key = "next") {
                Column(
                    Modifier.fillMaxWidth().clickable { start(next) }.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(if (next.progress != null) "Continue" else "Up next", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("${next.place()} · ${next.title}", color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("next"))
                }
            }
        }
        item(key = "seasons") {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(series.seasons, key = { it.id }) { season ->
                    Pill(season.name, selected = season.id == model.season) { model.choose(season.id) }
                }
            }
        }
        model.season?.let { season -> item(key = "download-season") { DownloadSeason(series.id, season, Modifier.padding(horizontal = 16.dp)) } }
        when (val episodes = model.episodes) {
            Load.Loading -> item(key = "loading") { LoadingGrid() }
            is Load.Failed -> item(key = "failed") { Failure(episodes) { model.season?.let { model.choose(it) } } }
            is Load.Ready -> {
                if (episodes.value.isEmpty()) item(key = "none") { Quiet("No episode in this season.") }
                itemsIndexed(episodes.value, key = { _, row -> row.id }) { at, episode ->
                    Appearing(episode.id, at, seen, Modifier.animateItem()) {
                        Episode(episode, next = episode.id == series.next?.id) { start(episode) }
                    }
                }
            }
        }
    }
}

/** Which version of [episode] plays: the film page's pills, one per version. */
@Composable
private fun VersionChoice(episode: EpisodeRow, onChoose: (Version) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which version?") },
        text = {
            // Landscape leaves the dialog little height: four versions or more scroll.
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("episode-versions"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(listOf(episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, fontSize = 13.sp)
                episode.versions.forEach { version ->
                    Pill(version.name, selected = false, Modifier.testTag("episode-version")) { onChoose(version) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Cream) } },
        containerColor = Raised,
        titleContentColor = Cream,
        textContentColor = Muted,
    )
}

@Composable
private fun Episode(episode: EpisodeRow, next: Boolean, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(horizontal = 16.dp).testTag("episode"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(STILL_WIDTH).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).border(1.dp, if (next) Cream else Line, RoundedCornerShape(8.dp))) {
            ServerImage(episode.still, Images.STILL, Modifier.fillMaxSize())
            episode.progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOfNotNull(episode.number?.let { "$it." }, episode.title).joinToString(" "),
                color = Cream,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                episode.minutes?.let { Text("${it}m", color = Muted, fontSize = 12.sp) }
                if (next) Text("Next", color = Cream, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                if (episode.watched) Icon(Icons.Check, contentDescription = "Watched", tint = Muted, modifier = Modifier.size(14.dp))
            }
            episode.overview?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (episode.downloadable) DownloadButton(Downloadable(episode.id, episode = true))
        }
    }
}

private val STILL_WIDTH: Dp = 132.dp
