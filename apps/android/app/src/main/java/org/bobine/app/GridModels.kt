package org.bobine.app

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Library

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
