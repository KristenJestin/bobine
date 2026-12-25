package org.bobine.app

import android.content.SharedPreferences
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Library
import org.bobine.core.LibraryAsk
import org.bobine.core.LibraryChoices
import org.bobine.core.LibrarySort
import org.bobine.core.Posters
import org.bobine.core.SeerrCard

/** What the line under a page's tools says of [LibrarySort] (#301). */
val LibrarySort.line: String get() = when (this) {
    LibrarySort.Added -> ListSort.Added.line
    LibrarySort.Title -> ListSort.Title.line
    LibrarySort.Year -> "Newest first"
    LibrarySort.Rating -> "Best rated first"
}

/**
 * What each library's grid was left on, its order and filters, for as long as the app lives; its
 * sort alone is kept on the phone too (#397), by the library's id: a library opened days later with
 * titles missing would look broken, one in the order the viewer chose does not.
 */
object LibraryAsks {
    private val kept = ConcurrentHashMap<String, LibraryAsk>()

    /** The preferences [NAME], given by the app before any library opens; none, nothing outlives the app. */
    @Volatile
    private var sorts: SharedPreferences? = null

    fun use(preferences: SharedPreferences) {
        sorts = preferences
    }

    /**
     * Keeps [ask] while the app lives, and its sort on the phone when the viewer [sorted]: a filter
     * set on a page of its own order (See all's, a genre's) leaves the library's sort as it was.
     */
    fun keep(library: Library, ask: LibraryAsk, sorted: Boolean = false) {
        kept[library.id] = ask.copy(letter = null)
        if (sorted) sorts?.edit()?.putString(library.id, ask.sort.name)?.apply()
    }

    /** The app closed: what it held in memory goes, the sorts on the phone stay (the tests' new start). */
    fun closed() = kept.clear()

    /** Forgets every library's, the sorts on the phone too: a test starts from nothing. */
    fun forget() {
        kept.clear()
        sorts?.edit()?.clear()?.commit()
        // A test's preferences stay out of the next one's, which gives its own or none.
        sorts = null
    }

    /**
     * What [page]'s grid opens on: that genre alone, by title, when it names one (#240); the newest
     * first from Recently added's See all; else as the library was left, else in the sort kept on
     * the phone, by title at first. A sort this version does not know reads as Title.
     */
    fun opening(page: Page.Shelf): LibraryAsk = when {
        page.genre != null -> LibraryAsk(genre = page.genre)
        page.newest -> LibraryAsk(sort = LibrarySort.Added)
        else -> kept[page.library.id] ?: LibraryAsk(sort = keptSort(page.library))
    }

    private fun keptSort(library: Library): LibrarySort {
        val name = sorts?.getString(library.id, null)
        return LibrarySort.entries.firstOrNull { it.name == name } ?: LibrarySort.Title
    }

    const val NAME = "library-sorts"
}

/**
 * A library's grid, in the order and under the filters of [ask], which the server applies over the
 * whole library. Its posters stand at their place in the library ([slots]), a page asked as the grid
 * comes near a place not there yet ([need]): a jump to a letter lands anywhere, with nothing loaded
 * between. A title added or removed while the library is read moves the others across pages: a
 * poster may come twice or be missed, never break the grid.
 */
class LibraryModel(
    private val core: BobineCore,
    val library: Library,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    ask: LibraryAsk = LibraryAsk(),
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    /** The order and the filters shown; [change] changes them. */
    var ask by mutableStateOf(ask.copy(letter = null))
        private set

    /** The library's posters at their place in it, null where their page is not there yet. */
    val slots = mutableStateListOf<Card?>()

    /** How many titles the filters leave; null before the first answer. */
    var total by mutableStateOf<Int?>(null)
        private set
    var failure by mutableStateOf<Load.Failed?>(null)
        private set

    /** Where the grid goes after a change or a jump: the screen scrolls there, then calls [arrived]. */
    var target by mutableStateOf<Int?>(null)
        private set

    /** The genres and decades to offer, asked when a sheet first needs them. */
    var choices by mutableStateOf<Load<LibraryChoices>?>(null)
        private set

    /** Bumped at each change: an answer to an older one is dropped. */
    private var generation = 0
    private val asking = mutableListOf<IntRange>()
    private val jobs = mutableListOf<Job>()
    private var jumping: Job? = null

    /** Asks the page that holds [index], unless it is there or on its way. */
    fun need(index: Int) {
        val known = total
        if (index < 0 || (known != null && index >= known)) return
        if (filled(index) || asking.any { index in it }) return
        // The empty stretch around it, a page long at most each way: a stretch longer than a page
        // is asked up to where the posters start again, so that scrolling up fills toward them.
        var from = index
        while (from > 0 && index - from < PAGE && !filled(from - 1)) from--
        var to = index + 1
        while (to - index < PAGE && (known == null || to < known) && !filled(to)) to++
        val start = maxOf(from, minOf(index, to - PAGE))
        request(start, ask)
    }

    /** Jumps to the first title of [letter] (`A` to `Z`, or `#`), loaded or not. */
    fun jump(letter: Char) {
        // Sliding along the alphabet asks letter after letter: only the last one lands.
        jumping?.cancel()
        jumping = request(0, ask.copy(letter = letter), jump = true)
    }

    fun arrived() {
        target = null
    }

    /** Shows the library in another order or under other filters: asked again from its start. */
    fun change(to: LibraryAsk) {
        val next = to.copy(letter = null)
        if (next == ask) return
        val sorted = next.sort != ask.sort
        ask = next
        LibraryAsks.keep(library, next, sorted)
        generation++
        jobs.forEach { it.cancel() }
        jobs.clear()
        asking.clear()
        slots.clear()
        total = null
        failure = null
        target = 0
        need(0)
    }

    /** Every filter off, the order kept. */
    fun clear() = change(ask.copy(unwatched = false, genre = null, decade = null))

    /** Asks again what failed. */
    fun retry() {
        failure = null
        need(slots.indexOfFirst { it == null }.takeIf { it >= 0 } ?: slots.size)
    }

    /** Asks the genres and decades, once. */
    fun loadChoices() {
        if (choices is Load.Ready || choices == Load.Loading) return
        choices = Load.Loading
        scope.launch { choices = loaded(io) { core.libraryChoices(library) } }
    }

    private fun filled(index: Int) = index < slots.size && slots[index] != null

    private fun request(start: Int, asked: LibraryAsk, jump: Boolean = false): Job {
        val mine = generation
        val range = start until start + PAGE
        if (!jump) asking += range
        failure = null
        jobs.removeAll { it.isCompleted }
        val job = scope.launch {
            try {
                val at = marks?.stamp() ?: 0L
                when (val page = loaded(io) { core.library(library, asked, start, PAGE) }) {
                    is Load.Ready -> if (mine == generation) {
                        marks?.heardCards(at, page.value.cards)
                        place(page.value)
                        if (jump) target = page.value.start.coerceAtMost(maxOf(0, page.value.total - 1))
                    }
                    is Load.Failed -> if (mine == generation) failure = page
                    Load.Loading -> {}
                }
            } finally {
                if (mine == generation && !jump) asking.remove(range)
            }
        }
        jobs += job
        return job
    }

    /** Puts a page's posters at their place, the count as the server gave it. */
    private fun place(page: Posters) {
        // A page that comes empty where the count said more: the library shrank, it ends there.
        val total = if (page.cards.isEmpty() && page.start < page.total) page.start else page.total
        while (slots.size > total) slots.removeAt(slots.size - 1)
        while (slots.size < total) slots.add(null)
        page.cards.forEachIndexed { at, card -> if (page.start + at < total) slots[page.start + at] = card }
        this.total = total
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
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf<Load<List<Card>>?>(null)
        private set

    /** "Not on your server": Seerr's titles for the same words (#246); empty without Seerr. */
    var elsewhere by mutableStateOf<List<SeerrCard>>(emptyList())
        private set
    private var asking: Job? = null

    /** Where the results are scrolled: kept while a title opened from them is on top. */
    val grid = LazyGridState()

    /**
     * The last tap on Search in the bar ([Places.searches]) whose keyboard opened: not again on the
     * way back from a title (#300).
     */
    var keyboardAnswered = 0

    fun type(text: String) {
        query = text
        asking?.cancel()
        val typed = text.trim()
        if (typed.isEmpty()) {
            results = null
            elsewhere = emptyList()
            return
        }
        asking = scope.launch {
            delay(pause)
            results = Load.Loading
            val at = marks?.stamp() ?: 0L
            val found = loaded(io) { core.search(typed) }
            if (found is Load.Ready) marks?.heardCards(at, found.value)
            if (query.trim() == typed) {
                results = found
                elsewhere = emptyList()
                // New results start at the top, not where the last ones were left.
                grid.requestScrollToItem(0)
            }
            // Seerr is asked once the server answered: its section ends the results. Out of reach,
            // it shows nothing rather than a failure under the server's results.
            val seerr = (loaded(io) { core.seerrSearch(typed) } as? Load.Ready)?.value.orEmpty()
            if (query.trim() == typed && found is Load.Ready) elsewhere = seerr
        }
    }

    /** Back from a title of "Not on your server": what was asked there shows here. */
    fun refreshElsewhere() {
        val typed = query.trim()
        if (typed.isEmpty() || elsewhere.isEmpty()) return
        scope.launch {
            val now = (loaded(io) { core.seerrSearch(typed) } as? Load.Ready)?.value ?: return@launch
            if (query.trim() == typed) elsewhere = now
        }
    }
}
