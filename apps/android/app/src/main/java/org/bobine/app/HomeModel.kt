package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Featured
import org.bobine.core.Home
import org.bobine.core.KeptHome
import org.bobine.core.Library
import org.bobine.core.Opens
import org.bobine.core.PlaylistCard
import org.bobine.core.WatchlistPage

/** A list of the Home that is not a library: its See all shows it whole. */
enum class Row(val heading: String) {
    ContinueWatching("Continue watching"),
    NextUp("Next up"),
}

/**
 * A row of the Home as the screen shows it: its [key] ([Slots]), its heading, its cards (or its
 * [playlists]), and what See all opens: the [library] its titles were added to, the Favorites,
 * every playlist, or the [row] whole.
 */
data class HomeRow(
    val heading: String,
    val cards: List<Card>,
    val library: Library? = null,
    val row: Row? = null,
    /** The playlists' row (#294): its cards. */
    val playlists: List<PlaylistCard> = emptyList(),
    /** The watchlist's tile (#338): its page as last read; none while its first read comes. */
    val watchlist: WatchlistPage? = null,
    val key: String = library?.let { Slots.library(it.id) } ?: when (row) {
        Row.ContinueWatching -> Slots.CONTINUE_WATCHING
        Row.NextUp -> Slots.NEXT_UP
        null -> heading
    },
) {
    val seeAll: Page
        get() = library?.let { Page.Shelf(it, newest = true) } ?: when (key) {
            Slots.MY_LIST -> Page.Lists
            Slots.PLAYLISTS -> Page.Playlists
            else -> Page.All(row ?: Row.ContinueWatching)
        }

    /** Continue watching: wide cards, the picture playing from where the viewer stopped (#284). */
    val wide: Boolean get() = key == Slots.CONTINUE_WATCHING

    /** The featured picture, a row like the others: no cards of its own. */
    val featured: Boolean get() = key == Slots.FEATURED

    /** Its posters show a favourite's heart (#327): not the Favorites', which all are. */
    val hearts: Boolean get() = key != Slots.MY_LIST

    /** The page [card] opens: from the Favorites, an episode's series on its season, as their page does (#327). */
    fun page(card: Card): Page = if (key == Slots.MY_LIST) card.favoritePage() else card.page()
}

/**
 * The Home's rows, in the order of [slots] (the viewer's, #284), the hidden and the empty ones
 * left out; the [featured] picture among them when it has a title. A title [Marks.left] (marked
 * watched by a press here) has left Continue watching and Next up.
 */
fun homeRows(
    home: Home,
    marks: Marks? = null,
    slots: List<Slot> = homeSlots(null, home.libraries),
    myList: List<Card> = emptyList(),
    featured: Boolean = false,
    playlists: List<PlaylistCard> = emptyList(),
    /** The watchlist as last read (#338); its tile shows whenever [slots] has it, empty or coming. */
    watchlist: WatchlistPage? = null,
): List<HomeRow> {
    val shelves = home.recentlyAdded.associateBy { Slots.library(it.library.id) }
    return slots.filter { it.shown }.mapNotNull { slot ->
        when (slot.key) {
            Slots.FEATURED -> HomeRow(slot.label, emptyList(), key = Slots.FEATURED).takeIf { featured }
            Slots.CONTINUE_WATCHING -> HomeRow(Row.ContinueWatching.heading, home.continueWatching.filterNot { marks?.left(it) == true }, row = Row.ContinueWatching)
            Slots.NEXT_UP -> HomeRow(Row.NextUp.heading, home.nextUp.filterNot { marks?.left(it) == true }, row = Row.NextUp)
            Slots.MY_LIST -> HomeRow(slot.label, myList, key = Slots.MY_LIST)
            Slots.PLAYLISTS -> HomeRow(slot.label, emptyList(), playlists = playlists, key = Slots.PLAYLISTS)
            Slots.WATCHLIST -> HomeRow(slot.label, emptyList(), watchlist = watchlist, key = Slots.WATCHLIST)
            else -> shelves[slot.key]?.let { HomeRow(slot.label, it.cards, it.library) }
        }?.takeIf { it.featured || it.key == Slots.WATCHLIST || it.cards.isNotEmpty() || it.playlists.isNotEmpty() }
    }
}

/** A row of the Home, whole: See all of Continue watching or Next up. */
class RowModel(
    private val core: BobineCore,
    val row: Row,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<List<Card>>>(Load.Loading)
        private set

    /** What the page shows: a title marked watched since the row was asked has left it, as on the Home. */
    val shown: Load<List<Card>>
        get() = state.let { now -> if (now is Load.Ready && marks != null) Load.Ready(now.value.filterNot(marks::left)) else now }

    fun load() {
        state = Load.Loading
        scope.launch {
            val at = marks?.stamp() ?: 0L
            state = loaded(io) {
                when (row) {
                    Row.ContinueWatching -> core.continueWatching()
                    Row.NextUp -> core.nextUp()
                }
            }.also { if (it is Load.Ready) marks?.heardCards(at, it.value) }
        }
    }
}

/** How long the Home's first rows wait for the top's titles after they answered (#238). */
const val FEATURED_WAIT_MS = 1_500L

/**
 * How long the Home's rows wait for the Favorites (#284) and the playlists (#294) after they
 * answered: later, they show the next time.
 */
const val MY_LIST_WAIT_MS = 1_000L

/** How long a featured title shows before the next one comes, as on the desktop. */
const val FEATURE_EVERY_MS = 8_000L

/**
 * The titles at the top of the Home (#238), one shown at a time: the next one comes every [every]
 * ms while the top is [seen] (the Home shown, not scrolled past it, the app in front), or with a
 * swipe.
 */
class Featuring(private val every: Long = FEATURE_EVERY_MS) {
    var titles by mutableStateOf<List<Featured>>(emptyList())
        private set

    /** Which of [titles] shows. */
    var at by mutableIntStateOf(0)
        private set

    val shown: Featured? get() = titles.getOrNull(at)

    /** Whether the top of the Home is on the screen: the titles turn only then. */
    @Volatile
    var seen = false

    /** The titles the server gave; the one showing stays when it is still among them. */
    fun show(titles: List<Featured>) {
        if (titles == this.titles) return
        val showing = shown?.id
        this.titles = titles
        at = titles.indexOfFirst { it.id == showing }.coerceAtLeast(0)
    }

    fun next() {
        if (titles.isNotEmpty()) at = (at + 1) % titles.size
    }

    fun previous() {
        if (titles.isNotEmpty()) at = (at - 1 + titles.size) % titles.size
    }

    /**
     * Turns to the next title every [every] ms while [seen], for as long as the caller lasts. A
     * title changed meanwhile (a swipe) is given its whole time.
     */
    suspend fun turn() {
        while (true) {
            val from = at
            delay(every)
            if (seen && titles.size > 1 && at == from) next()
        }
    }
}

/**
 * What a start signed in hands its Home (#324): the Home kept at the last start ([kept]), shown at
 * once under the logo, and the fresh one, asked at once beside the question whether the server
 * answers. The Home takes the fresh one once ([take]); a Home made later asks its own.
 */
class HomeStart(val kept: KeptHome?, private var home: Deferred<Load<Home>>?) {
    private var unshown = kept

    @Synchronized
    fun take(): Deferred<Load<Home>>? = home.also { home = null }

    /** The Home kept, for the first Home only: one made later has a fresher one to show. */
    @Synchronized
    fun takeKept(): KeptHome? = unshown.also { unshown = null }

    companion object {
        /** Asks the Home at once, then reads the one kept: neither waits for the other. */
        suspend fun asked(core: BobineCore, scope: CoroutineScope, io: CoroutineContext = Dispatchers.IO): HomeStart {
            val home = scope.async { loaded(io) { core.home() } }
            val kept = runCatching { withContext(io) { core.keptHome() } }.getOrNull()
            return HomeStart(kept, home)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
    /** How long the first rows wait for the top's titles, so that the picture does not push them down. */
    private val featuredWait: Long = FEATURED_WAIT_MS,
    /** Where the order of the rows is kept, per account (#284). */
    private val layouts: HomeLayouts = MemoryHomeLayouts(),
    /** How long the rows wait for the Favorites and the playlists, so that a slow server does not hold the Home back. */
    private val myListWait: Long = MY_LIST_WAIT_MS,
    /** At a start: the Home kept, shown at once, and the fresh one, already asked (#324). */
    private val start: HomeStart? = null,
) {
    var state by mutableStateOf<Load<Home>>(Load.Loading)
        private set

    /** The account signed in, whose order the Home shows: read once, at the first load. */
    private var account: String? = null

    /** The order the viewer chose; null while they never did. */
    var layout by mutableStateOf<HomeLayout?>(null)
        private set

    /** Whether the row [key], never a library's, is shown: what is hidden is not asked. */
    private fun wanted(key: String) = homeSlots(layout, emptyList(), watchlist = true).any { it.key == key && it.shown }

    /** The rows Edit Home lists, in the Home's order: none before the Home has its libraries. */
    val slots: List<Slot>
        get() = (state as? Load.Ready)?.value?.let { homeSlots(layout, it.libraries, hasWatchlist) }.orEmpty()

    /**
     * The watchlist's tile (#338): its page as last read, from the server or kept from the last
     * start; null while none is chosen, or none was read yet.
     */
    var watchlist by mutableStateOf<WatchlistPage?>(null)
        private set

    /** A watchlist was just chosen and its first read has not come: its tile shows its placeholder. */
    var watchlistComing by mutableStateOf(false)
        private set

    /** Whether the Home has the watchlist's tile: it has one, or one is coming. */
    val hasWatchlist: Boolean get() = watchlist != null || watchlistComing

    /** The watchlist, read too late to show without pushing the rows: shown the next time the Home shows. */
    @Volatile
    private var lateWatchlist: WatchlistPage? = null
    private var readingWatchlist: Job? = null

    /** The favourites, the last added first: shown as a row of the Home (#284). */
    private var listed by mutableStateOf<List<Card>>(emptyList())

    /** The Favorites' row: a title taken out since the Home was asked has left it at once. */
    val myList: List<Card> get() = listed.filter { marks?.shown(it.key, Mark.MyList, true) != false }

    /** The playlists' row (#294): the ten made last, the last first. */
    var playlists by mutableStateOf<List<PlaylistCard>>(emptyList())
        private set

    /** Edit Home is open. */
    var editing by mutableStateOf(false)

    /** Puts the row [key] at [to], at once on the Home and kept for the next start. */
    fun move(key: String, to: Int) {
        val now = slots
        keep(now.moved(key, to))
    }

    /** Moves the row [key] [by] places, up when negative: what Move up and Move down do. */
    fun moveBy(key: String, by: Int) {
        val at = slots.indexOfFirst { it.key == key }
        if (at >= 0) move(key, at + by)
    }

    /**
     * Shows or hides the row [key]: hidden, it keeps its place for when it comes back. The featured
     * picture, the Favorites and the playlists, never asked while hidden, are asked when shown, and
     * come when they answer.
     */
    fun show(key: String, shown: Boolean) {
        keep(slots.map { if (it.key == key) it.copy(shown = shown) else it })
        if (!shown) return
        when (key) {
            Slots.FEATURED -> scope.launch { (loaded(io) { core.featured() } as? Load.Ready)?.let { featuring.show(it.value) } }
            Slots.MY_LIST -> scope.launch { myList()?.let { heardList(marks?.stamp() ?: 0L, it) } }
            Slots.PLAYLISTS -> scope.launch { homePlaylists()?.let { playlists = it } }
            Slots.WATCHLIST -> readWatchlist()
        }
    }

    /**
     * The watchlist chosen in the Settings (#338), or none: its tile shows its placeholder at once
     * and the watchlist is read; with none, the tile leaves.
     */
    fun watchlistChosen(chosen: Boolean) {
        watchlist = null
        lateWatchlist = null
        watchlistComing = chosen
        // Another playlist's titles are not this one's: no bookmark until it is read (#358).
        marks?.let { it.heardWatchlist(it.stamp(), null) }
        if (chosen) readWatchlist(again = true)
    }

    /**
     * Reads the watchlist (#338), which takes out what is past its day: when the Home shows, never
     * in a loop, and not while its tile is hidden and known. Nothing waits for it: it takes the tile's place
     * when the tile is shown or coming, or the Home is not shown yet; else it shows the next time,
     * so that no row moves under the finger. A failure keeps what is shown (the tile of the last
     * start, with no server).
     */
    private fun readWatchlist(again: Boolean = false) {
        // Hidden, it is read only to know whether there is one: Edit Home offers it then.
        if (!wanted(Slots.WATCHLIST) && hasWatchlist) return
        if (readingWatchlist?.isActive == true) {
            if (!again) return
            readingWatchlist?.cancel()
        }
        readingWatchlist = scope.launch {
            val at = marks?.stamp() ?: 0L
            when (val read = loaded(io) { core.watchlist() }) {
                is Load.Ready -> {
                    val page = read.value
                    // The bookmarks are on the posters, over them: they move nothing, and come at once (#358).
                    marks?.heardWatchlist(at, page)
                    when {
                        page == null -> {
                            watchlist = null
                            watchlistComing = false
                        }
                        hasWatchlist || state !is Load.Ready -> {
                            watchlist = page
                            watchlistComing = false
                        }
                        else -> lateWatchlist = page
                    }
                }
                is Load.Failed -> watchlistComing = false
                Load.Loading -> {}
            }
        }
    }


    // SharedPreferences' apply() writes to disk off the main thread already: called here, in
    // order, two quick changes are never kept the wrong way round.
    private fun keep(now: List<Slot>) {
        if (now.isEmpty()) return
        val chosen = now.layout()
        layout = chosen
        layouts.keep(account ?: return, chosen)
    }

    /** The titles at the top (#238). */
    val featuring = Featuring()

    /** Pulled down: the Home is asked again, and the indicator shows until it answers. */
    var pulled by mutableStateOf(false)
        private set
    private var refreshing: Job? = null

    /** Seerr is set up: the Home's pills open Discover (#246). */
    var discover by mutableStateOf(false)
        private set

    /** The top's titles that came too late to show with the rows: shown the next time the Home shows. */
    @Volatile
    private var late: List<Featured>? = null

    /** The Favorites, come too late to show with the rows: shown the next time the Home shows. */
    @Volatile
    private var lateList: Pair<Long, List<Card>>? = null

    /** The playlists, come too late to show with the rows: shown the next time the Home shows. */
    @Volatile
    private var latePlaylists: List<PlaylistCard>? = null

    /**
     * Asks the Home, and the top's titles beside it: the Home shows once both have answered, the
     * titles waited for [featuredWait] ms at most after the rows, so nothing jumps under the
     * finger. Titles later than that are kept for the next time ([refresh]); a server that gives
     * none, or fails, leaves the rows at the top. Hidden, the titles are neither asked nor waited for.
     */
    fun load() {
        state = Load.Loading
        scope.launch {
            if (account == null) {
                account = runCatching { withContext(io) { core.accountKey() } }.getOrNull().orEmpty()
                layout = withContext(io) { layouts.read(account.orEmpty()) }
            }
            // At a start, the Home kept shows at once, in the viewer's order, and the fresh one
            // takes its place as a refresh does (#324).
            val kept = start?.takeKept()
            if (kept != null) {
                featuring.show(kept.featured)
                listed = kept.myList
                playlists = kept.playlists
                watchlist = kept.watchlist
                marks?.let { it.heardWatchlist(it.stamp(), kept.watchlist) }
                state = Load.Ready(kept.home)
                refresh()
                return@launch
            }
            val top = if (wanted(Slots.FEATURED)) scope.async { loaded(io) { core.featured() } } else null
            readWatchlist()
            val home = asked()
            val featured = if (home is Load.Ready && top != null) withTimeoutOrNull(featuredWait) { top.await() } else null
            when {
                featured is Load.Ready -> featuring.show(featured.value)
                top != null -> top.invokeOnCompletion { failure ->
                    if (failure == null) (top.getCompleted() as? Load.Ready)?.let { late = it.value }
                }
            }
            state = home
            seerr()
        }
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
            late?.let { featuring.show(it) }
            late = null
            lateWatchlist?.let { watchlist = it }
            lateWatchlist = null
            readWatchlist()
            // What shows stays: titles where there were none wait for the next time.
            if (wanted(Slots.FEATURED)) scope.launch {
                (loaded(io) { core.featured() } as? Load.Ready)?.let { if (featuring.shown != null) featuring.show(it.value) else late = it.value }
            }
            val now = asked()
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
            pulled = false
            seerr()
        }
    }

    /**
     * Play on a featured [title]: a film plays (asking where to start when it was started), a
     * series plays the episode its page would play next; with none, its page opens.
     */
    fun play(title: Featured, play: (PlayRequest) -> Unit, open: (Page) -> Unit) {
        when (title.opens) {
            Opens.Film -> play(PlayRequest(title.id))
            Opens.Series -> scope.launch {
                when (val series = loaded(io) { core.series(title.id) }) {
                    is Load.Ready -> series.value.next?.let { play(PlayRequest(it.id)) } ?: open(Page.Series(title.id))
                    // Not reached: its page says why, with Try again.
                    is Load.Failed -> open(Page.Series(title.id))
                    Load.Loading -> {}
                }
            }
        }
    }

    /**
     * A tap on the play button of a title in progress: it plays from where the viewer stopped,
     * without asking; a series' own card (no episode to play) opens its page.
     */
    fun resume(card: Card, play: (PlayRequest) -> Unit, open: (Page) -> Unit) {
        if (card.opens == Opens.Series && card.key == card.id) open(card.page()) else play(PlayRequest(card.key))
    }

    /** Whether Seerr is set up, from what the core keeps: no request. */
    private suspend fun seerr() {
        discover = runCatching { withContext(io) { core.seerrSettings().configured } }.getOrDefault(false)
    }

    /** The favourites alone, or null when they cannot be had. */
    private suspend fun myList(): List<Card>? = runCatching { withContext(io) { core.myList() } }.getOrNull()

    /** The playlists of the row, or null when they cannot be had. */
    private suspend fun homePlaylists(): List<PlaylistCard>? = runCatching { withContext(io) { core.homePlaylists() } }.getOrNull()

    private fun heardList(at: Long, mine: List<Card>) {
        listed = mine
        marks?.heardCards(at, mine)
    }

    /**
     * The rows, and the Favorites and the playlists beside them when their rows are shown: waited
     * for [myListWait] ms at most after the rows; later, they show the next time the Home shows. A
     * failure leaves them as they were.
     */
    private suspend fun asked(): Load<Home> {
        val at = marks?.stamp() ?: 0L
        lateList?.let { (asked, mine) -> heardList(asked, mine) }
        lateList = null
        latePlaylists?.let { playlists = it }
        latePlaylists = null
        val list = if (wanted(Slots.MY_LIST)) scope.async { myList() } else null
        val shelf = if (wanted(Slots.PLAYLISTS)) scope.async { homePlaylists() } else null
        // The start's, asked beside whether the server answers: taken once.
        val ahead = start?.take()
        return (ahead?.await() ?: loaded(io) { core.home() }).also { home ->
            if (home !is Load.Ready) return@also
            with(home.value) { marks?.heardCards(at, continueWatching + nextUp + recentlyAdded.flatMap { it.cards }) }
            withTimeoutOrNull(myListWait) {
                list?.join()
                shelf?.join()
            }
            list?.let { beside(it, now = { mine -> heardList(at, mine) }, later = { mine -> lateList = at to mine }) }
            shelf?.let { beside(it, now = { found -> playlists = found }, later = { found -> latePlaylists = found }) }
        }
    }

    /** What [asking] answered: shown [now] when it came in time, else kept for the next time ([later]). */
    private fun <T> beside(asking: Deferred<T?>, now: (T) -> Unit, later: (T) -> Unit) {
        if (asking.isCompleted && !asking.isCancelled) {
            asking.getCompleted()?.let(now)
        } else {
            asking.invokeOnCompletion { failure ->
                if (failure == null) asking.getCompleted()?.let(later)
            }
        }
    }
}
