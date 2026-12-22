package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
