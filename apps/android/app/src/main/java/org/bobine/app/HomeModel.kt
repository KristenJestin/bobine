package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Featured
import org.bobine.core.Home
import org.bobine.core.Library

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
        this.titles = titles
    }

    fun next() {}

    fun previous() {}

    /** Turns to the next title every [every] ms while [seen], for as long as the caller lasts. */
    suspend fun turn() {}
}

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

    fun load() {
        state = Load.Loading
        scope.launch { state = asked() }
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
            val now = asked()
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
            pulled = false
        }
    }

    /**
     * Play on a featured [title]: a film plays (asking where to start when it was started), a
     * series plays the episode its page would play next; with none, its page opens.
     */
    fun play(title: Featured, play: (PlayRequest) -> Unit, open: (Page) -> Unit) {}

    private suspend fun asked(): Load<Home> {
        val at = marks?.stamp() ?: 0L
        return loaded(io) { core.home() }.also { home ->
            if (home is Load.Ready) {
                with(home.value) { marks?.heardCards(at, continueWatching + nextUp + recentlyAdded.flatMap { it.cards }) }
            }
        }
    }
}
