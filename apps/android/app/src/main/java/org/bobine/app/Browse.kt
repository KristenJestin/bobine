package org.bobine.app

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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.savedstate.SavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.Card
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

    /**
     * A series' page, on [season] when it names one; [toNext] when it was opened for the episode to
     * watch (a card of an episode, a notification), which it scrolls to once.
     */
    data class Series(val id: String, val season: String? = null, val toNext: Boolean = false) : Page

    data object Search : Page

    /** My list, and the playlists above it (#237). */
    data object Lists : Page

    data class Playlist(val id: String, val name: String) : Page

    /** A person's page, their films and series (#240): the [name] and the [photo] are the face's. */
    data class Person(val id: String, val name: String, val photo: Picture? = null) : Page

    /** Every collection of the server. */
    data object Collections : Page

    /** A collection's page; its [name] shows while it comes. */
    data class Collection(val id: String, val name: String) : Page

    data object Settings : Page

    /** Seerr's rows and the viewer's requests (#246): opened from the Home's pills once Seerr is set up. */
    data object Discover : Page

    /** A title of Seerr the server does not hold, to request it; [title] names it while it loads. */
    data class Request(val kind: SeerrKind, val tmdb: Long, val title: String) : Page
}

/** A page on the stack, with its model and where it was scrolled, kept while it is under another. */
private class Entry(val page: Page, val model: Any?) {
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
private fun model(page: Page, core: BobineCore, scope: CoroutineScope, marks: Marks, restored: LibraryAsk? = null): Any? = when (page) {
    Page.Home -> HomeModel(core, scope, marks = marks).apply { load() }
    is Page.Shelf -> LibraryModel(core, page.library, scope, ask = restored ?: LibraryAsks.opening(page), marks = marks).apply { need(0) }
    is Page.All -> RowModel(core, page.row, scope, marks = marks).apply { load() }
    is Page.Film -> FilmModel(core, page.id, scope, marks = marks).apply { load() }
    is Page.Series -> SeriesModel(core, page.id, scope, marks = marks, opening = page.season, toNext = page.toNext).apply { load() }
    Page.Search -> SearchModel(core, scope, marks = marks)
    Page.Lists -> ListsModel(core, scope, marks = marks).apply { load() }
    is Page.Playlist -> PlaylistModel(core, page.id, page.name, scope).apply { load() }
    is Page.Person -> PersonModel(core, page.id, scope, marks = marks).apply { load() }
    Page.Collections -> CollectionsModel(core, scope).apply { load() }
    is Page.Collection -> CollectionModel(core, page.id, scope, marks = marks).apply { load() }
    // Made by its screen, with the downloads it shows.
    Page.Settings -> null
    Page.Discover -> DiscoverModel(core, scope).apply { load() }
    is Page.Request -> RequestModel(core, page.kind, page.tmdb, scope).apply { load() }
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
    // What a page or a poster marked (#236): the pages under it, the Home, show it too.
    val marks = remember(core) { Marks(core, scope) }
    val playlists = remember(core) { Playlists(core, scope) }
    // The pages outlive the activity (the system closing the app, a change of font size or
    // language) in its saved state, under a key of their own: ids and titles, nothing else.
    val registry = (context as? SavedStateRegistryOwner)?.savedStateRegistry
    val pages = remember {
        val saved = registry?.takeIf { it.isRestored }?.consumeRestoredStateForKey(SAVED_PAGES)
        BackStack(Entry(Page.Home, model(Page.Home, core, scope, marks))).apply {
            pagesOf(saved).filter { it.page != Page.Home }.forEach { push(Entry(it.page, model(it.page, core, scope, marks, it.ask))) }
        }
    }
    DisposableEffect(registry) {
        registry?.unregisterSavedStateProvider(SAVED_PAGES)
        registry?.registerSavedStateProvider(SAVED_PAGES) {
            saved(pages.entries.map { Kept(it.page, (it.model as? LibraryModel)?.ask) })
        }
        onDispose { registry?.unregisterSavedStateProvider(SAVED_PAGES) }
    }
    val open: (Page) -> Unit = { page ->
        // A double tap on a poster opens its page once.
        if (pages.entries.last().page != page) pages.push(Entry(page, model(page, core, scope, marks)))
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
                is PlaylistModel -> model.refresh()
            }
        }
    }
    CompositionLocalProvider(
        LocalImages provides images,
        LocalSignedOut provides onSignedOut,
        LocalPlay provides onPlay,
        LocalMarks provides marks,
        LocalPlaylists provides playlists,
        LocalLibraries provides ((pages.entries.first().model as? HomeModel)?.state as? Load.Ready)?.value?.libraries.orEmpty(),
    ) {
        Box(Modifier.fillMaxSize()) {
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
                    is Page.Shelf -> LibraryScreen(entry.model as LibraryModel, entry.grid, open, back, title = page.genre ?: page.library.name)
                    is Page.All -> CardsScreen(entry.model as RowModel, entry.grid, open, back)
                    is Page.Film -> FilmScreen(entry.model as FilmModel, entry.scroll, open, back)
                    is Page.Series -> SeriesScreen(entry.model as SeriesModel, entry.list, open, back)
                    Page.Search -> (entry.model as SearchModel).let { SearchScreen(it, it.grid, open, back) }
                    Page.Lists -> ListsScreen(entry.model as ListsModel, entry.grid, open, back)
                    is Page.Playlist -> PlaylistScreen(entry.model as PlaylistModel, entry.list, open, back)
                    is Page.Person -> PersonScreen(entry.model as PersonModel, page, entry.grid, open, back)
                    Page.Collections -> CollectionsScreen(entry.model as CollectionsModel, entry.grid, open, back)
                    is Page.Collection -> CollectionScreen(entry.model as CollectionModel, page, entry.scroll, open, back)
                    Page.Settings -> SettingsScreen(core, account, entry.scroll, back)
                    Page.Discover -> DiscoverScreen(entry.model as DiscoverModel, entry.list, open, back)
                    is Page.Request -> RequestScreen(entry.model as RequestModel, page.title, entry.scroll, open, back)
                }
            }
            MarkFailure(marks, Modifier.align(Alignment.BottomCenter))
        }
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
                "discover" -> Kept(Page.Discover)
                "request" -> Kept(Page.Request(SeerrKind.valueOf(page.getString("kind")!!), page.getLong("tmdb"), page.getString("title")!!))
                else -> null
            }
        }.getOrNull()
    }

internal fun Card.page(): Page = when (opens) {
    Opens.Film -> Page.Film(id)
    // A card of an episode (Continue watching, Next up) opens its series on it.
    Opens.Series -> Page.Series(id, toNext = key != id)
}

/** The page a face of a cast opens. */
internal fun org.bobine.core.Person.page(): Page = Page.Person(id, name, photo)
