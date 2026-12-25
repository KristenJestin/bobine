package org.bobine.app

import android.content.Context
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.savedstate.SavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Downloads
import org.bobine.core.Library
import org.bobine.core.LibraryAsk
import org.bobine.core.LibraryKind
import org.bobine.core.LibrarySort
import org.bobine.core.Opens
import org.bobine.core.Picture
import org.bobine.core.PictureKind
import org.bobine.core.SeerrKind

/** A page of the browser: what the back stack holds. */
sealed interface Page {
    data object Home : Page

    /**
     * A library's grid: as it was left, by title at first; the [newest] first from Recently added's
     * See all; that [genre] alone, by title, when it names one (#240).
     */
    data class Shelf(val library: Library, val newest: Boolean = false, val genre: String? = null) : Page

    /** A row's See all, when the row is its own list (Continue watching, Next up). */
    data class All(val row: Row) : Page

    data class Film(val id: String) : Page

    /** A series' page, on [season] when it names one, else on the episode to watch's; at its top. */
    data class Series(val id: String, val season: String? = null) : Page

    data object Search : Page

    /** The Favorites (#237, #294). */
    data object Lists : Page

    data class Playlist(val id: String, val name: String) : Page

    /** Every playlist, with its sort (#294): See all of the Home's row. */
    data object Playlists : Page

    /** The watchlist (#338): its tile on the Home opens it. */
    data object Watchlist : Page

    /** A person's page, their films and series (#240): the [name] and the [photo] are the face's. */
    data class Person(val id: String, val name: String, val photo: Picture? = null) : Page

    /** Every collection of the server. */
    data object Collections : Page

    /** A collection's page; its [name] shows while it comes. */
    data class Collection(val id: String, val name: String) : Page

    data object Settings : Page

    /** The downloads on the phone (#149): a page over the Home's, from its menu (#294). */
    data object Downloads : Page

    /** Seerr's rows and the viewer's requests (#246): opened from the Home's pills once Seerr is set up. */
    data object Discover : Page

    /** A title of Seerr the server does not hold, to request it; [title] names it while it loads. */
    data class Request(val kind: SeerrKind, val tmdb: Long, val title: String) : Page
}

/**
 * A page on the stack, with its model and where it was scrolled, kept while it is under another.
 * The model is made the first time it is asked: the Home under the Downloads opened with no
 * server asks the server nothing.
 */
private class Entry(val page: Page, val restored: LibraryAsk?, make: () -> Any?) {
    private val making = lazy(make)
    val model: Any? by making

    /** The model when it was made already; none otherwise. */
    val made: Any? get() = if (making.isInitialized()) making.value else null

    val list = LazyListState()
    val grid = LazyGridState()
    val scroll = ScrollState(0)
}

/** The libraries the Home listed: where a genre's pill opens its grid (#240). */
internal val LocalLibraries = compositionLocalOf<List<Library>> { emptyList() }

/**
 * The grid a genre's pill opens: the first library of that [kind], on that [genre] alone; none when
 * the Home lists no such library.
 */
internal fun genrePage(libraries: List<Library>, kind: LibraryKind, genre: String): Page.Shelf? =
    libraries.firstOrNull { it.kind == kind }?.let { Page.Shelf(it, genre = genre) }

/** Says the session ended: the server no longer accepts the token. */
internal val LocalSignedOut = compositionLocalOf<(String) -> Unit> { {} }

/** Plays a film or an episode of the server: the player opens over the page, which stays as it was. */
internal val LocalPlay = compositionLocalOf<(PlayRequest) -> Unit> { {} }

/** The model of [page]; a library's grid opens on [restored] when the saved state kept one. */
private fun model(
    page: Page,
    core: BobineCore,
    scope: CoroutineScope,
    marks: Marks,
    downloads: Downloads?,
    startDownloads: () -> Unit,
    /** The Favorites' part and sorts, and the playlists' sort, kept on the phone (#285, #294). */
    listsChoice: ListsChoice,
    restored: LibraryAsk? = null,
    /** Where the Home's order is kept (#284). */
    layouts: HomeLayouts = MemoryHomeLayouts(),
    /** At a start: the Home kept, and the fresh one already asked (#324). */
    start: HomeStart? = null,
): Any? = when (page) {
    Page.Home -> HomeModel(core, scope, marks = marks, layouts = layouts, start = start).apply { load() }
    is Page.Shelf -> LibraryModel(core, page.library, scope, ask = restored ?: LibraryAsks.opening(page), marks = marks).apply { need(0) }
    is Page.All -> RowModel(core, page.row, scope, marks = marks).apply { load() }
    is Page.Film -> FilmModel(core, page.id, scope, marks = marks, downloads = downloads).apply { load() }
    is Page.Series -> SeriesModel(core, page.id, scope, marks = marks, opening = page.season).apply { load() }
    Page.Search -> SearchModel(core, scope, marks = marks)
    Page.Lists -> ListsModel(core, scope, marks = marks, choice = listsChoice).apply { load() }
    is Page.Playlist -> PlaylistModel(core, page.id, page.name, scope).apply { load() }
    Page.Playlists -> PlaylistsModel(core, scope, choice = listsChoice).apply { load() }
    Page.Watchlist -> WatchlistModel(core, scope, marks = marks).apply { load() }
    is Page.Person -> PersonModel(core, page.id, scope, marks = marks).apply { load() }
    Page.Collections -> CollectionsModel(core, scope).apply { load() }
    is Page.Collection -> CollectionModel(core, page.id, scope, marks = marks).apply { load() }
    Page.Downloads -> downloads?.let { DownloadsModel(it, scope) { startDownloads() } }
    // Made by its screen, with the downloads it shows.
    Page.Settings -> null
    Page.Discover -> DiscoverModel(core, scope).apply { load() }
    is Page.Request -> RequestModel(core, page.kind, page.tmdb, scope).apply { load() }
}

/** What the browser shows: a place, and its pages. */
private data class Shown(val place: Place, val entries: List<Entry>)

/**
 * Signed in: the places of the bottom bar (#238), the Home, the search and the Favorites, each with
 * its own pages, each page sliding over the one it came from and back; the downloads are a page over
 * the Home's (#294). The phone's back gesture goes back a page, then to the Home, then out of the
 * app. [offline]: the server cannot be reached, the app opens on the downloads and the other pages
 * say so, with [onRetry]; [asking] while the start still waits for its answer.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    /** A notification of the downloads tapped, until they are opened ([onDownloadsTapped]). */
    downloadsTap: Boolean = false,
    onDownloadsTapped: () -> Unit = {},
    downloads: Downloads? = null,
    offline: Boolean = false,
    asking: Boolean = false,
    /** Asks the server again; says whether it answered. */
    onRetry: (suspend () -> Boolean)? = null,
    /** At a start: the Home kept, shown at once, and the fresh one already asked (#324). */
    start: HomeStart? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val images = remember(core) { Images(core, context.cacheDir) }
    // What a page or a poster marked (#236): the pages under it, the Home, show it too.
    val marks = remember(core) { Marks(core, scope) }
    val playlists = remember(core) { Playlists(core, scope) }
    val watchlistAsk = remember(core) { WatchlistAsk(core) }
    val startDownloads = { Downloading.start(context) }
    val listsChoice = remember { SharedListsChoice(context.getSharedPreferences(SharedListsChoice.NAME, Context.MODE_PRIVATE)) }
    val layouts = remember { SharedHomeLayouts(context.getSharedPreferences(SharedHomeLayouts.NAME, Context.MODE_PRIVATE)) }
    // Each library's sort, kept on the phone (#397): given before any library opens.
    remember { LibraryAsks.use(context.getSharedPreferences(LibraryAsks.NAME, Context.MODE_PRIVATE)) }
    val make = { page: Page, restored: LibraryAsk? ->
        Entry(page, restored) { model(page, core, scope, marks, downloads, startDownloads, listsChoice, restored, layouts, start) }
    }
    // The places outlive the activity (the system closing the app, a change of font size or
    // language) in its saved state, under a key of their own: ids and titles, nothing else.
    val registry = (context as? SavedStateRegistryOwner)?.savedStateRegistry
    val places = remember {
        val kept = placesOf(registry?.takeIf { it.isRestored }?.consumeRestoredStateForKey(SAVED_PAGES))
        Places(kept?.current ?: Place.Home, { entry: Entry -> entry.page }) { place ->
            val pages = kept?.pages?.get(place).orEmpty()
            BackStack(make(place.first, null), pages.drop(1).map { make(it.page, it.ask) })
        }.apply {
            // With no server, the app opens on the downloads, the Home under them.
            if (offline && downloads != null) openDownloads { make(Page.Downloads, null) }
        }
    }
    DisposableEffect(registry) {
        registry?.unregisterSavedStateProvider(SAVED_PAGES)
        registry?.registerSavedStateProvider(SAVED_PAGES) {
            savedPlaces(places.current, places.opened().mapValues { (_, entries) -> entries.map { Kept(it.page, (it.made as? LibraryModel)?.ask ?: it.restored) } })
        }
        onDispose { registry?.unregisterSavedStateProvider(SAVED_PAGES) }
    }
    // The server answering while the start still waited: the Home. Back by itself (the retry
    // every few seconds), the place stays as it is, and works again.
    var wasAsking by remember { mutableStateOf(asking) }
    var wasOffline by remember { mutableStateOf(offline) }
    LaunchedEffect(offline, asking) {
        if (homeOnReturn(asked = wasAsking, showedDownloads = wasOffline, offline = offline)) places.backOnline()
        // The start showed the Home kept while it asked, and the server does not answer.
        if (downloadsOnLoss(wasOffline = wasOffline, offline = offline) && downloads != null) places.openDownloads { make(Page.Downloads, null) }
        wasAsking = asking
        wasOffline = offline
    }
    // Try again pressed, and the server answers: the Home.
    val retry: (() -> Unit)? = onRetry?.let { ask ->
        {
            scope.launch { if (ask()) places.backOnline() }
            Unit
        }
    }
    // The pages shown, made here, before Back is asked about them: a place the saved state brought
    // back holds them before anything showed them. With no server, only the downloads show.
    val place = places.current
    val shown = if (places.unreachable(offline)) null else places.stack(place).entries
    BackHandler(enabled = places.canGoBack) { places.back() }
    val open: (Page) -> Unit = { page ->
        val pages = places.stack()
        when {
            // See all of the Favorites on the Home (#284): their place, not a page over the Home.
            page == Page.Lists -> places.go(Place.Lists)
            // From the Home's menu, or its Downloads button with no server (#294).
            page == Page.Downloads -> places.openDownloads { make(page, null) }
            // A double tap on a poster opens its page once.
            pages.entries.last().page != page -> pages.push(make(page, null))
        }
    }
    // A notification of the downloads: the downloads, over the Home.
    LaunchedEffect(downloadsTap) {
        if (!downloadsTap) return@LaunchedEffect
        if (downloads != null) places.openDownloads { make(Page.Downloads, null) }
        onDownloadsTapped()
    }
    // The series on the season of its new episode, for the account it was told to only.
    LaunchedEffect(tap) {
        if (tap == null) return@LaunchedEffect
        tap.page(withContext(Dispatchers.IO) { core.accountKey() })?.let { page ->
            places.go(Place.Home)
            open(page)
        }
        onTapped()
    }
    // Back from the player: the progress and the watched mark are the server's again.
    LaunchedEffect(played) {
        if (played > 0) {
            when (val model = places.opened(places.current)?.entries?.last()?.made) {
                is FilmModel -> model.refresh()
                is SeriesModel -> model.refresh()
                is PlaylistModel -> model.refresh()
            }
        }
    }
    // A second tap on a place at its first page: that page goes back to its top.
    LaunchedEffect(places.tops) {
        if (places.tops == 0) return@LaunchedEffect
        val first = places.opened(places.current)?.entries?.first() ?: return@LaunchedEffect
        when (first.page) {
            Page.Home -> first.list.animateScrollToItem(0)
            Page.Lists -> first.grid.animateScrollToItem(0)
            Page.Search -> (first.made as? SearchModel)?.grid?.animateScrollToItem(0)
            else -> {}
        }
    }
    // The keyboard takes the bar's place: the search's results end above it.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    CompositionLocalProvider(
        LocalImages provides images,
        LocalSignedOut provides onSignedOut,
        LocalPlay provides onPlay,
        LocalMarks provides marks,
        LocalPlaylists provides playlists,
        LocalWatchlist provides watchlistAsk,
        LocalLibraries provides (places.home(offline)?.state as? Load.Ready)?.value?.libraries.orEmpty(),
    ) {
        Column(Modifier.fillMaxSize().background(Ink)) {
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    // The bar keeps clear of the navigation bar at the bottom: the pages above it need
                    // not. On a side, in landscape, the pages still keep clear of it themselves.
                    .then(if (typing) Modifier else Modifier.consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))),
            ) {
                // A new version floats over the Home, above the bar (#343).
                UnderUpdate(home = shown?.lastOrNull()?.page == Page.Home) {
                    // With no server, only the downloads show; the other pages say why, and lead there.
                    if (shown == null) {
                        Unreachable(asking, retry, onDownloads = { open(Page.Downloads) }.takeIf { downloads != null })
                    } else {
                        Pages(Shown(place, shown), places, account, core, open, onOpenFile, onSignOut, offline, asking, retry, onPlay)
                    }
                }
                MarkFailure(marks, Modifier.align(Alignment.BottomCenter))
            }
            if (!typing) PlacesBar(Place.entries, places.current) { places.tap(it) }
        }
    }
}

/**
 * The Home's model once the Home was opened: made here when a page over it was brought back by the
 * saved state, as before; with no server, only when it was made already, so nothing is asked.
 */
private fun Places<Entry>.home(offline: Boolean): HomeModel? =
    opened(Place.Home)?.entries?.first()?.let { if (offline) it.made else it.model } as? HomeModel

/** The pages of the place shown: another place fades in, a page slides over the one it came from. */
@Composable
private fun Pages(
    shown: Shown,
    places: Places<Entry>,
    account: Account,
    core: BobineCore,
    open: (Page) -> Unit,
    onOpenFile: () -> Unit,
    onSignOut: () -> Unit,
    offline: Boolean,
    asking: Boolean,
    onRetry: (() -> Unit)?,
    onPlay: (PlayRequest) -> Unit,
) {
    AnimatedContent(
        targetState = shown,
        transitionSpec = {
            when {
                targetState.place != initialState.place -> fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                targetState.entries.size >= initialState.entries.size ->
                    (slideInHorizontally(tween(320)) { it / 3 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { -it / 8 } + fadeOut(tween(220)))
                else ->
                    (slideInHorizontally(tween(320)) { -it / 8 } + fadeIn(tween(320))) togetherWith
                        (slideOutHorizontally(tween(320)) { it / 3 } + fadeOut(tween(220)))
            }
        },
        contentKey = { it.entries.last() },
        label = "pages",
        // In landscape the navigation bar and a camera's cutout sit on a side: the pages keep
        // clear of them, their ground under.
        modifier = Modifier.fillMaxSize().background(Ink)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) { now ->
        val entry = now.entries.last()
        val pages = places.stack(now.place)
        val back = { pages.back(from = entry) }
        // A place's own page has no Back: the bar is there.
        val first = entry === now.entries.first()
        when (val page = entry.page) {
            Page.Home -> HomeScreen(entry.model as HomeModel, entry.list, account, open, onOpenFile, onSignOut)
            is Page.Shelf -> LibraryScreen(entry.model as LibraryModel, entry.grid, open, back, title = page.genre ?: page.library.name)
            is Page.All -> CardsScreen(entry.model as RowModel, entry.grid, open, back)
            is Page.Film -> FilmScreen(entry.model as FilmModel, entry.scroll, open, back)
            is Page.Series -> SeriesScreen(entry.model as SeriesModel, entry.list, open, back)
            Page.Search -> (entry.model as SearchModel).let { SearchScreen(it, it.grid, open, back.takeUnless { first }, keyboard = places.searches) }
            Page.Lists -> ListsScreen(entry.model as ListsModel, entry.grid, open, back.takeUnless { first })
            is Page.Playlist -> PlaylistScreen(entry.model as PlaylistModel, entry.list, open, back)
            Page.Playlists -> PlaylistsScreen(entry.model as PlaylistsModel, entry.grid, open, back)
            Page.Watchlist -> WatchlistScreen(entry.model as WatchlistModel, entry.list, open, back)
            is Page.Person -> PersonScreen(entry.model as PersonModel, page, entry.grid, open, back)
            Page.Collections -> CollectionsScreen(entry.model as CollectionsModel, entry.grid, open, back)
            is Page.Collection -> CollectionScreen(entry.model as CollectionModel, page, entry.scroll, open, back)
            Page.Settings -> SettingsScreen(core, account, entry.scroll, back, places.home(offline))
            Page.Discover -> DiscoverScreen(entry.model as DiscoverModel, entry.list, open, back)
            is Page.Request -> RequestScreen(entry.model as RequestModel, page.title, entry.scroll, open, back)
            Page.Downloads -> (entry.model as? DownloadsModel)?.let { model ->
                DownloadsScreen(
                    model,
                    offline = offline,
                    asking = asking,
                    onBack = back,
                    onRetry = onRetry.takeIf { offline && !asking },
                    onPlay = { onPlay(PlayRequest(it)) },
                    list = entry.list,
                )
            }
        }
    }
}

/**
 * A page that needs the server, with none: why, Try again ([onRetry]) and the Downloads
 * ([onDownloads], when the phone keeps some); [asking] while the start waits for it.
 */
@Composable
internal fun Unreachable(asking: Boolean, onRetry: (() -> Unit)?, onDownloads: (() -> Unit)?) {
    // The mark waits while the server is asked, and is lost once it is known gone (#346); asked
    // again after, the ball climbs back first.
    val animations = StartLogo.animations()
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(asking) { if (!asking) lost = true }
    val seconds = reelSeconds(animations, asking, until = unreachableMoves(asking))
    Column(
        Modifier.fillMaxSize().statusBarsPadding().padding(24.dp).testTag("unreachable"),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Reel({ unreachablePose(asking, lost, seconds.floatValue.takeIf { animations }) }, 56.dp, Modifier.testTag("unreachable-mark"))
        Text(
            if (asking) "Connecting to the server…" else "The server cannot be reached.",
            color = Cream,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            "What is downloaded still plays, from Downloads.",
            color = Muted,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
        )
        if (!asking && onRetry != null) Pill("Try again", selected = false, Modifier.testTag("unreachable-retry"), onClick = onRetry)
        if (onDownloads != null) Pill("Downloads", selected = false, Modifier.testTag("unreachable-downloads"), onClick = onDownloads)
    }
}

private const val SAVED_PAGES = "org.bobine.app.pages"

/** A page as the saved state keeps it, and the order and filters of a library's grid. */
internal data class Kept(val page: Page, val ask: LibraryAsk? = null)

/** The pages as the saved state keeps them: ids, titles and filters, never a token or an address. */
internal fun saved(pages: List<Kept>): Bundle = Bundle().apply {
    putParcelableArrayList(
        "pages",
        ArrayList(
            pages.map { (page, ask) ->
                when (page) {
                    Page.Home -> bundleOf("page" to "home")
                    is Page.Shelf -> bundleOf(
                        "page" to "shelf",
                        "id" to page.library.id,
                        "name" to page.library.name,
                        "kind" to page.library.kind.name,
                        "newest" to page.newest,
                        "genre" to page.genre,
                    ).apply {
                        if (ask != null) {
                            putString("sort", ask.sort.name)
                            putBoolean("unwatched", ask.unwatched)
                            putString("filter-genre", ask.genre)
                            ask.decade?.let { putInt("decade", it) }
                        }
                    }
                    is Page.All -> bundleOf("page" to "all", "row" to page.row.name)
                    is Page.Film -> bundleOf("page" to "film", "id" to page.id)
                    is Page.Series -> bundleOf("page" to "series", "id" to page.id, "season" to page.season)
                    Page.Search -> bundleOf("page" to "search")
                    Page.Lists -> bundleOf("page" to "lists")
                    is Page.Playlist -> bundleOf("page" to "playlist", "id" to page.id, "name" to page.name)
                    Page.Playlists -> bundleOf("page" to "playlists")
                    Page.Watchlist -> bundleOf("page" to "watchlist")
                    is Page.Person -> bundleOf(
                        "page" to "person",
                        "id" to page.id,
                        "name" to page.name,
                        "photo" to page.photo?.item,
                        "tag" to page.photo?.tag,
                    )
                    Page.Collections -> bundleOf("page" to "collections")
                    is Page.Collection -> bundleOf("page" to "collection", "id" to page.id, "name" to page.name)
                    Page.Settings -> bundleOf("page" to "settings")
                    Page.Downloads -> bundleOf("page" to "downloads")
                    Page.Discover -> bundleOf("page" to "discover")
                    is Page.Request -> bundleOf("page" to "request", "kind" to page.kind.name, "tmdb" to page.tmdb, "title" to page.title)
                }
            },
        ),
    )
}

/** The pages [saved] kept; what cannot be read again is left out. */
internal fun pagesOf(saved: Bundle?): List<Kept> =
    saved?.let { BundleCompat.getParcelableArrayList(it, "pages", Bundle::class.java) }.orEmpty().mapNotNull { page ->
        runCatching {
            when (page.getString("page")) {
                "home" -> Kept(Page.Home)
                "shelf" -> Kept(
                    Page.Shelf(
                        Library(page.getString("id")!!, page.getString("name")!!, LibraryKind.valueOf(page.getString("kind")!!)),
                        page.getBoolean("newest"),
                        page.getString("genre"),
                    ),
                    page.getString("sort")?.let { sort ->
                        LibraryAsk(
                            sort = LibrarySort.valueOf(sort),
                            unwatched = page.getBoolean("unwatched"),
                            genre = page.getString("filter-genre"),
                            decade = if (page.containsKey("decade")) page.getInt("decade") else null,
                        )
                    },
                )
                "all" -> Kept(Page.All(Row.valueOf(page.getString("row")!!)))
                "film" -> Kept(Page.Film(page.getString("id")!!))
                "series" -> Kept(Page.Series(page.getString("id")!!, page.getString("season")))
                "search" -> Kept(Page.Search)
                "lists" -> Kept(Page.Lists)
                "playlists" -> Kept(Page.Playlists)
                "watchlist" -> Kept(Page.Watchlist)
                "playlist" -> Kept(Page.Playlist(page.getString("id")!!, page.getString("name")!!))
                "person" -> Kept(
                    Page.Person(
                        page.getString("id")!!,
                        page.getString("name")!!,
                        page.getString("photo")?.let { item -> page.getString("tag")?.let { Picture(item, PictureKind.Primary, it) } },
                    ),
                )
                "collections" -> Kept(Page.Collections)
                "collection" -> Kept(Page.Collection(page.getString("id")!!, page.getString("name")!!))
                "settings" -> Kept(Page.Settings)
                "downloads" -> Kept(Page.Downloads)
                "discover" -> Kept(Page.Discover)
                "request" -> Kept(Page.Request(SeerrKind.valueOf(page.getString("kind")!!), page.getLong("tmdb"), page.getString("title")!!))
                else -> null
            }
        }.getOrNull()
    }

internal fun Card.page(): Page = when (opens) {
    Opens.Film -> Page.Film(id)
    // A card of an episode (Continue watching, Next up) opens its series, on the season to watch.
    Opens.Series -> Page.Series(id)
}

/** The page a face of a cast opens. */
internal fun org.bobine.core.Person.page(): Page = Page.Person(id, name, photo)
