package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Card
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

class HomeModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<Home>>(Load.Loading)
        private set

    /** Pulled down: the Home is asked again, and the indicator shows until it answers. */
    var pulled by mutableStateOf(false)
        private set
    private var refreshing: Job? = null

    /** Seerr is set up: the Home's pills open Discover (#246). */
    var discover by mutableStateOf(false)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            state = asked()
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
            val now = asked()
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
            pulled = false
            seerr()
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
