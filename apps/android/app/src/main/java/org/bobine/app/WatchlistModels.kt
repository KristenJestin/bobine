package org.bobine.app

import androidx.compose.runtime.compositionLocalOf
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
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.WatchDelay
import org.bobine.core.WatchlistChoices
import org.bobine.core.WatchlistPage

// The watchlist (#338): one of the viewer's playlists, chosen in the Settings and shown as what they
// want to watch, its watched titles leaving it a few days later. The rules are the core's
// (`crates/bobine-mobile/src/watchlist.rs`, over `bobine_core::watchlist`): the phone adds none.

/** What the tile and the page say of how many titles are left: `24 to watch`, `Nothing to watch`. */
fun toWatchLine(count: Int): String = if (count == 0) "Nothing to watch" else "$count to watch"

/** What the page says when the watchlist holds nothing at all. */
const val WATCHLIST_EMPTY = "Add a film or a series with Watchlist on its page, or by a long press on its poster."

/** The watchlist's page shows no bookmark on its posters: everything there is in it (#358). */
const val WATCHLIST_BOOKMARKS = false

/** What a screen reader says with a title whose poster wears the bookmark (#358). */
const val IN_WATCHLIST_SAID = "In your watchlist"

/** What the page says when no watchlist is chosen any more (chosen elsewhere, or its playlist gone). */
const val NO_WATCHLIST = "No watchlist is chosen. Choose one of your playlists in Settings."

/**
 * Whether the watchlist holds the film or the series [id], [show]n at once as the core last knew it
 * (no request; else [now] stays), then as the server says it: nothing waits for the server, and a
 * failure keeps what shows. Null with none chosen: no button.
 */
internal fun CoroutineScope.askInWatchlist(core: BobineCore, id: String, io: CoroutineContext, now: Boolean?, show: (Boolean?) -> Unit) {
    show(core.inWatchlistKnown(id) ?: now)
    launch { (loaded(io) { core.inWatchlist(id) } as? Load.Ready)?.let { show(it.value) } }
}

/** What a poster's long press asks (#338): whether the watchlist holds its title, known at once, then the server's word. */
class WatchlistAsk(private val core: BobineCore, private val io: CoroutineContext = Dispatchers.IO) {
    fun known(id: String): Boolean? = core.inWatchlistKnown(id)

    suspend fun asked(id: String): Load<Boolean?> = loaded(io) { core.inWatchlist(id) }
}

/** The watchlist's question for the browser's posters; none where there is no server. */
internal val LocalWatchlist = compositionLocalOf<WatchlistAsk?> { null }

/** Plays [cards] through from the first: each title after the one before, a series by its next episode. */
fun playWatchlist(cards: List<Card>): PlayRequest? =
    cards.firstOrNull()?.let { first -> PlayRequest(first.key, playlist = cards.drop(1).map { Queued(it.key, it.title) }) }

/**
 * The watchlist's page: what is left to watch, then what was watched and when it leaves. It is read
 * from the server each time the page opens, which takes out what is past its day; with no server, the
 * page of the last start shows, and a change is refused in one line. Keep puts a watched title back
 * above at once; Remove from Watchlist takes one out at once, the server asked once Undo has passed.
 */
class WatchlistModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val undoFor: Long = PlaylistModel.UNDO_MS,
    /** The marks the posters show: the bookmarks follow each read of the page (#358). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<WatchlistPage?>>(Load.Loading)
        private set
    private var refreshing: Job? = null

    /** The titles kept since the page was read: above at once. */
    private val kept = mutableStateListOf<String>()

    /** The titles taken out whose Undo has not passed, or whose answer has not come. */
    private val out = mutableStateListOf<String>()
    private val waiting = mutableMapOf<String, Job>()

    /** The reads of the page started so far. */
    private var reads = 0

    /**
     * For each title kept or taken out that the server agreed to, the reads started before it
     * answered: one started after says it, and only then is the title left to the server's page.
     */
    private val answered = mutableMapOf<String, Int>()

    /** The last title taken out, while Undo can bring it back. */
    var taken by mutableStateOf<Card?>(null)
        private set

    /** Why the last change did not take. */
    var said by mutableStateOf<Said?>(null)
        private set

    fun load() {
        state = Load.Loading
        scope.launch { state = read() }
    }

    /** Read again, back from the player or a title's page: what is shown stays until it answers. */
    fun refresh() {
        if (state !is Load.Ready || refreshing?.isActive == true) return
        refreshing = scope.launch {
            val now = read()
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
        }
    }

    /** The server's watchlist; with none to answer, the one kept at the last start, read on the phone. */
    private suspend fun read(): Load<WatchlistPage?> {
        val number = ++reads
        val at = marks?.stamp() ?: 0L
        val read = loaded(io) { core.watchlist() }
        if (read is Load.Failed && !read.signedOut) {
            val kept = runCatching { withContext(io) { core.keptHome()?.watchlist } }.getOrNull()
            if (kept != null) return Load.Ready(kept)
        }
        if (read is Load.Ready) {
            settle(number)
            marks?.heardWatchlist(at, read.value)
        }
        return read
    }

    /** What the server's page read [number] says of the titles kept or taken out before it started. */
    private fun settle(number: Int) {
        val settled = answered.filterValues { it < number }.keys
        kept.removeAll(settled)
        out.removeAll(settled)
        settled.forEach { answered.remove(it) }
    }

    private val page: WatchlistPage? get() = (state as? Load.Ready)?.value

    /** What is left to watch, in the playlist's order, the titles kept since at the end. */
    val toWatch: List<Card>
        get() {
            val page = page ?: return emptyList()
            val back = page.watched.filter { it.id in kept }.map { it.copy(caption = it.year?.toString()) }
            return (page.toWatch + back).filterNot { it.id in out }
        }

    /** The watched titles, `Leaves in 5 days` under each. */
    val watched: List<Card>
        get() = page?.watched.orEmpty().filterNot { it.id in kept || it.id in out }

    /** Play all: what is left to watch, from the first. None when nothing is. */
    fun playAll(): PlayRequest? = playWatchlist(toWatch)

    /** Keep: [card] goes back above at once; a refusal puts it back and says why. */
    fun keep(card: Card) {
        if (card.id in kept) return
        kept += card.id
        said = null
        scope.launch {
            val asked = loaded(io) { core.keepInWatchlist(card.id) }
            if (asked is Load.Ready) answered[card.id] = reads
            if (asked is Load.Failed) {
                kept -= card.id
                if (asked.signedOut) state = asked else said = Said(asked.why, (said?.count ?: 0) + 1)
            }
        }
    }

    /** Remove from Watchlist: [card] leaves at once; Undo brings it back until the server is asked. */
    fun remove(card: Card) {
        if (card.id in out) return
        out += card.id
        taken = card
        said = null
        waiting[card.id] = scope.launch {
            delay(undoFor)
            if (taken == card) taken = null
            val asked = loaded(io) { core.setInWatchlist(card.id, on = false, watched = false) }
            waiting.remove(card.id)
            if (asked is Load.Ready) {
                answered[card.id] = reads
                marks?.leftWatchlist(card.id)
            }
            if (asked is Load.Failed) {
                out -= card.id
                if (asked.signedOut) state = asked else said = Said(asked.why, (said?.count ?: 0) + 1)
            }
        }
    }

    /** Undo: the last title taken out comes back where it was, and the server is never asked. */
    fun undo() {
        val card = taken ?: return
        waiting.remove(card.id)?.cancel()
        out -= card.id
        taken = null
    }

    /** The line was shown long enough. */
    fun dismiss(shown: Said) {
        if (said == shown) said = null
    }
}

/**
 * The Settings' lines of the watchlist (#338): which playlist it is (None, one of the playlists, or a
 * new one), and when its watched titles leave. A choice shows at once; a refusal puts it back and
 * says why. The [home] under the Settings shows the tile's placeholder at once, or loses its tile.
 */
class WatchlistSettingsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val home: HomeModel? = null,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var choices by mutableStateOf<Load<WatchlistChoices>>(Load.Loading)
        private set

    /** Why the last change did not take. */
    var error by mutableStateOf<String?>(null)
        private set

    fun load() {
        choices = Load.Loading
        scope.launch { choices = loaded(io) { core.watchlistChoices() } }
    }

    private val ready: WatchlistChoices? get() = (choices as? Load.Ready)?.value

    /** The name of the playlist chosen; null with none. */
    val chosenName: String? get() = ready?.let { now -> now.playlists.firstOrNull { it.id == now.chosen }?.name }

    /** The playlist [playlist] as the watchlist, or none. */
    fun choose(playlist: String?) {
        val before = ready ?: return
        if (playlist == before.chosen) return
        change(before.copy(chosen = playlist), chosen = true) { core.chooseWatchlist(playlist, before.delay) }
    }

    /** How long a watched title stays. */
    fun chooseDelay(delay: WatchDelay) {
        val before = ready ?: return
        val chosen = before.chosen ?: return
        if (delay == before.delay) return
        change(before.copy(delay = delay), chosen = false) { core.chooseWatchlist(chosen, delay) }
    }

    /** A new playlist named [name], chosen as the watchlist. Nothing for a name of only spaces. */
    fun make(name: String): Boolean {
        val trimmed = name.trim()
        val before = ready ?: return false
        if (trimmed.isEmpty()) return false
        error = null
        scope.launch {
            when (val made = loaded(io) { core.makeWatchlist(trimmed, before.delay) }) {
                is Load.Ready -> {
                    home?.watchlistChosen(true)
                    choices = loaded(io) { core.watchlistChoices() }
                }
                is Load.Failed -> error = made.why
                Load.Loading -> {}
            }
        }
        return true
    }

    /** Shows [next] at once and [ask]s the server; a refusal puts [before] back. */
    private fun change(next: WatchlistChoices, chosen: Boolean, ask: () -> Unit) {
        val before = ready ?: return
        error = null
        choices = Load.Ready(next.copy(playlists = next.playlists.map { it.copy(holds = it.id == next.chosen) }))
        scope.launch {
            when (val asked = loaded(io) { ask() }) {
                is Load.Ready -> if (chosen) home?.watchlistChosen(next.chosen != null)
                is Load.Failed -> {
                    choices = Load.Ready(before)
                    error = asked.why
                }
                Load.Loading -> {}
            }
        }
    }
}
