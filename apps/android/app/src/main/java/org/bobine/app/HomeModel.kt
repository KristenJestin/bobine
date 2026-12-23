package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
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
import org.bobine.core.Library
import org.bobine.core.Opens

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

/**
 * The Home's rows, in order: the empty ones left out. A title shown [watched] (marked since the
 * Home was asked) has left Continue watching and Next up.
 */
fun homeRows(home: Home, watched: (Card) -> Boolean = { false }): List<HomeRow> = buildList {
    val watching = home.continueWatching.filterNot(watched)
    val next = home.nextUp.filterNot(watched)
    if (watching.isNotEmpty()) add(HomeRow(Row.ContinueWatching.heading, watching, row = Row.ContinueWatching))
    if (next.isNotEmpty()) add(HomeRow(Row.NextUp.heading, next, row = Row.NextUp))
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
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<List<Card>>>(Load.Loading)
        private set

    /** What the page shows: a title marked watched since the row was asked has left it, as on the Home. */
    val shown: Load<List<Card>>
        get() = state.let { now -> if (now is Load.Ready && marks != null) Load.Ready(now.value.filterNot(marks::watched)) else now }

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

@OptIn(ExperimentalCoroutinesApi::class)
class HomeModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
    /** How long the first rows wait for the top's titles, so that the picture does not push them down. */
    private val featuredWait: Long = FEATURED_WAIT_MS,
) {
    var state by mutableStateOf<Load<Home>>(Load.Loading)
        private set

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

    /**
     * Asks the Home, and the top's titles beside it: the Home shows once both have answered, the
     * titles waited for [featuredWait] ms at most after the rows, so nothing jumps under the
     * finger. Titles later than that are kept for the next time ([refresh]); a server that gives
     * none, or fails, leaves the rows at the top.
     */
    fun load() {
        state = Load.Loading
        scope.launch {
            val top = scope.async { loaded(io) { core.featured() } }
            val home = asked()
            val featured = if (home is Load.Ready) withTimeoutOrNull(featuredWait) { top.await() } else null
            when {
                featured is Load.Ready -> featuring.show(featured.value)
                else -> top.invokeOnCompletion { failure ->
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
            // What shows stays: titles where there were none wait for the next time.
            scope.launch {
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

    /** Whether Seerr is set up, from what the core keeps: no request. */
    private suspend fun seerr() {
        discover = runCatching { withContext(io) { core.seerrSettings().configured } }.getOrDefault(false)
    }

    private suspend fun asked(): Load<Home> {
        val at = marks?.stamp() ?: 0L
        return loaded(io) { core.home() }.also { home ->
            if (home is Load.Ready) {
                with(home.value) { marks?.heardCards(at, continueWatching + nextUp + recentlyAdded.flatMap { it.cards }) }
            }
        }
    }
}
