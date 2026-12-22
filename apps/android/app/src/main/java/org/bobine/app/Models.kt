package org.bobine.app

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.CoreException
import org.bobine.core.EpisodeRow
import org.bobine.core.FilmPage
import org.bobine.core.Home
import org.bobine.core.Library
import org.bobine.core.SeriesPage

/** What a screen asked of the core: on its way, there, or why not. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>

    data class Ready<T>(val value: T) : Load<T>

    /** [signedOut]: the server no longer accepts the token, the app goes back to the sign-in. */
    data class Failed(val why: String, val signedOut: Boolean = false) : Load<Nothing>
}

/**
 * Runs [call] off the main thread; what it threw becomes a [Load.Failed] said for the user. A
 * cancelled call is not a failure: it goes on up, and nothing is shown for it.
 */
suspend fun <T> loaded(io: CoroutineContext, call: () -> T): Load<T> = try {
    Load.Ready(withContext(io) { call() })
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: CoreException) {
    Load.Failed(failure.message ?: "The server could not be asked.", failure.signedOut)
} catch (failure: Exception) {
    Load.Failed("The server could not be asked.")
}

/** A list of the Home that is not a library: its See all shows it whole. */
enum class Row(val heading: String) {
    ContinueWatching("Continue watching"),
    NextUp("Next up"),
}

/**
 * A row of the Home as the screen shows it: its heading, its cards, and what See all opens: the
 * [library] its titles were added to, or the [row] whole.
 */
data class HomeRow(val heading: String, val cards: List<Card>, val library: Library? = null, val row: Row? = null) {
    val seeAll: Page get() = library?.let { Page.Shelf(it, newest = true) } ?: Page.All(row ?: Row.ContinueWatching)
}

/** The Home's rows, in order: the empty ones left out. */
fun homeRows(home: Home): List<HomeRow> = buildList {
    if (home.continueWatching.isNotEmpty()) add(HomeRow(Row.ContinueWatching.heading, home.continueWatching, row = Row.ContinueWatching))
    if (home.nextUp.isNotEmpty()) add(HomeRow(Row.NextUp.heading, home.nextUp, row = Row.NextUp))
    home.recentlyAdded.filter { it.cards.isNotEmpty() }.forEach { shelf ->
        add(HomeRow("Recently added in ${shelf.library.name}", shelf.cards, shelf.library))
    }
}

/** A row of the Home, whole: See all of Continue watching or Next up. */
class RowModel(
    private val core: BobineCore,
    val row: Row,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var state by mutableStateOf<Load<List<Card>>>(Load.Loading)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            state = loaded(io) {
                when (row) {
                    Row.ContinueWatching -> core.continueWatching()
                    Row.NextUp -> core.nextUp()
                }
            }
        }
    }
}

class HomeModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var state by mutableStateOf<Load<Home>>(Load.Loading)
        private set

    /** Pulled down: the Home is asked again, and the indicator shows until it answers. */
    var pulled by mutableStateOf(false)
        private set
    private var refreshing: Job? = null

    fun load() {
        state = Load.Loading
        scope.launch { state = loaded(io) { core.home() } }
    }

    /**
     * Asks the Home again while it stays shown: on the way back to it, when the app comes back, or
     * [pull]ed down. A failure keeps what is shown, unless the server ended the session. Nothing to
     * do while it first loads, or failed (Try again is there).
     */
    fun refresh(pull: Boolean = false) {
        if (state !is Load.Ready || refreshing?.isActive == true) return
        pulled = pull
        refreshing = scope.launch {
            val now = loaded(io) { core.home() }
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
            pulled = false
        }
    }
}

/**
 * A library's grid: a page of posters at first, the next one as the grid nears its end; by title,
 * or the [newest] first (Recently added's See all).
 */
class LibraryModel(
    private val core: BobineCore,
    val library: Library,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    val newest: Boolean = false,
) {
    val cards = mutableStateListOf<Card>()
    var total by mutableStateOf<Int?>(null)
        private set
    var failure by mutableStateOf<Load.Failed?>(null)
        private set
    private var asking = false

    /**
     * How many posters the server gave, the next page starting there. A title added or removed
     * while the library is read moves the others across pages: a poster may come twice (shown
     * once) or be missed, never break the grid.
     */
    private var received = 0
    private var ended = false
    private val shown = HashSet<String>()

    /** Asks the next page, unless one is on its way or every poster is there. */
    fun more() {
        val known = total
        if (asking || ended || (known != null && received >= known)) return
        asking = true
        failure = null
        scope.launch {
            val asked = loaded(io) { if (newest) core.recentlyAdded(library, received, PAGE) else core.library(library, received, PAGE) }
            when (val page = asked) {
                is Load.Ready -> {
                    received += page.value.cards.size
                    ended = page.value.cards.isEmpty()
                    cards += page.value.cards.filter { shown.add(it.key) }
                    total = page.value.total
                }
                is Load.Failed -> failure = page
                Load.Loading -> {}
            }
            asking = false
        }
    }

    companion object {
        const val PAGE = 60
    }
}

/** A film's page, and the version whose tracks it shows. */
class FilmModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var state by mutableStateOf<Load<FilmPage>>(Load.Loading)
        private set
    var version by mutableStateOf(0)

    fun load() {
        state = Load.Loading
        scope.launch { state = loaded(io) { core.film(id) } }
    }

    /** Asked again, back from the player: the page stays as it is until the server answers. */
    fun refresh() {
        scope.launch { (loaded(io) { core.film(id) } as? Load.Ready)?.let { state = it } }
    }
}

/**
 * A series' page: its seasons, the episodes of the one chosen. It opens on the season of the
 * episode to watch next, else on the first.
 */
class SeriesModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The season shown first: a notification's, else the next episode's, else the first. */
    private val opening: String? = null,
) {
    var state by mutableStateOf<Load<SeriesPage>>(Load.Loading)
        private set
    var season by mutableStateOf<String?>(null)
        private set
    var episodes by mutableStateOf<Load<List<EpisodeRow>>>(Load.Loading)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            val page = loaded(io) { core.series(id) }
            state = page
            if (page is Load.Ready) {
                val first = opening ?: page.value.next?.season ?: page.value.seasons.firstOrNull()?.id
                if (first != null) choose(first) else episodes = Load.Ready(emptyList())
            }
        }
    }

    /** Asked again, back from the player: the page stays as it is until the server answers. */
    fun refresh() {
        scope.launch {
            (loaded(io) { core.series(id) } as? Load.Ready)?.let { state = it }
            val shown = season ?: return@launch
            val found = loaded(io) { core.episodes(id, shown) }
            if (found is Load.Ready && season == shown) episodes = found
        }
    }

    /** Shows [season]'s episodes; the season shown is asked again only after it failed. */
    fun choose(season: String) {
        if (season == this.season && episodes !is Load.Failed) return
        this.season = season
        episodes = Load.Loading
        scope.launch {
            val found = loaded(io) { core.episodes(id, season) }
            if (this@SeriesModel.season == season) episodes = found
        }
    }
}

/** The search: what was typed, asked once the typing pauses for [pause] ms. */
class SearchModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val pause: Long = 300,
) {
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf<Load<List<Card>>?>(null)
        private set
    private var asking: Job? = null

    /** Where the results are scrolled: kept while a title opened from them is on top. */
    val grid = LazyGridState()

    /** The keyboard opens with the search, once: not again on the way back from a title. */
    var keyboardAsked = false

    fun type(text: String) {
        query = text
        asking?.cancel()
        val typed = text.trim()
        if (typed.isEmpty()) {
            results = null
            return
        }
        asking = scope.launch {
            delay(pause)
            results = Load.Loading
            val found = loaded(io) { core.search(typed) }
            if (query.trim() == typed) {
                results = found
                // New results start at the top, not where the last ones were left.
                grid.requestScrollToItem(0)
            }
        }
    }
}

/** The facts under a title: `1998 · 1h 50m · PG-13`. */
fun facts(year: Int?, minutes: Int?, ageRating: String?): String = listOfNotNull(
    year?.toString(),
    minutes?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
    ageRating,
).joinToString(" · ")

/** The browser's pages, the one shown last: what is opened goes on top, Back takes it off. */
class BackStack<T>(first: T) {
    var entries by mutableStateOf(listOf(first))
        private set

    fun push(entry: T) {
        entries = entries + entry
    }

    /**
     * Takes the top page off, never the Home: a page sliding away still takes a tap, so two
     * quick Backs come here twice. [from], the page whose Back it is, when it is no longer on
     * top, goes back no further.
     */
    fun back(from: T? = null) {
        if (entries.size <= 1 || (from != null && entries.last() !== from)) return
        entries = entries.dropLast(1)
    }
}
