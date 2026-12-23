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
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Lists
import org.bobine.core.Opens
import org.bobine.core.PlaylistChoice
import org.bobine.core.PlaylistLine

// My list and the playlists (#237): the desktop's Lists (#60), whose words and rules the core
// keeps (`crates/bobine-mobile/src/lists.rs`).

/** What My list says when it holds nothing, and how to fill it. */
const val MY_LIST_EMPTY = "Films and series you add to My list show here."
const val MY_LIST_HOW = "Press My list on a film's or a series' page, or long-press a poster and choose Add to My list."

/** What a playlist's page says when it holds nothing: the desktop's words. */
const val PLAYLIST_EMPTY = "Add a movie, a series or an episode from its page."

/** My list's page: the playlists above, the favourites under them, the last added first. */
class ListsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<Lists>>(Load.Loading)
        private set
    private var refreshing: Job? = null

    fun load() {
        state = Load.Loading
        scope.launch { state = asked() }
    }

    /**
     * Asks again while the page stays shown: back on it from a page, or the app back from another.
     * A title put in My list elsewhere is there then; a failure keeps what is shown.
     */
    fun refresh() {
        if (state !is Load.Ready || refreshing?.isActive == true) return
        refreshing = scope.launch {
            val now = asked()
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
        }
    }

    /** The favourites shown: one taken out of My list since the page was asked has left it. */
    fun myList(lists: Lists): List<Card> = lists.myList.filter { marks?.shown(it.key, Mark.MyList, true) != false }

    private suspend fun asked(): Load<Lists> {
        val at = marks?.stamp() ?: 0L
        return loaded(io) { core.lists() }.also { if (it is Load.Ready) marks?.heardCards(at, it.value.myList) }
    }
}

/** `0 titles`, `1 title`, `3 titles`, as the desktop counts them. */
fun titles(count: Int): String = if (count == 1) "1 title" else "$count titles"

/** How much of a title was watched: `Watched`, `23% watched`; nothing when it was never started. */
fun watchedLine(line: PlaylistLine): String? =
    if (line.watched) "Watched" else line.progress?.let { "${(it * 100).toInt().coerceIn(1, 99)}% watched" }

/** What a playlist's line says in the player's Next: a film's title, an episode's series and place. */
fun PlaylistLine.label(): String = if (opens == Opens.Film || caption.isEmpty()) title else "$title · $caption"

/** Plays [lines] through from the one at [from]: each after the one before, nothing after the last. */
fun playThrough(lines: List<PlaylistLine>, from: Int): PlayRequest =
    PlayRequest(lines[from].id, playlist = lines.drop(from + 1).map { Queued(it.id, it.label()) })

/** Where Play all starts: the first title not finished; the first when every one is. */
fun firstUnfinished(lines: List<PlaylistLine>): Int = lines.indexOfFirst { !it.watched }.coerceAtLeast(0)

/**
 * A playlist's page: its titles in order. A title taken out leaves at once, and the server is
 * asked only once [undoFor] ms passed without Undo; a refusal puts it back and says why.
 */
class PlaylistModel(
    private val core: BobineCore,
    val id: String,
    val name: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val undoFor: Long = UNDO_MS,
) {
    var state by mutableStateOf<Load<List<PlaylistLine>>>(Load.Loading)
        private set

    /** The places taken out whose Undo has not passed, or whose answer has not come. */
    private val out = mutableStateListOf<String>()
    private val waiting = mutableMapOf<String, Job>()

    /** The last title taken out, while Undo can bring it back. */
    var taken by mutableStateOf<PlaylistLine?>(null)
        private set

    /** Why the last change did not take. */
    var said by mutableStateOf<Said?>(null)
        private set

    fun load() {
        state = Load.Loading
        scope.launch { state = loaded(io) { core.playlist(id) } }
    }

    /** Asked again, back from the player or a title's page: what is shown stays until it answers. */
    fun refresh() {
        scope.launch { (loaded(io) { core.playlist(id) } as? Load.Ready)?.let { state = it } }
    }

    /** The titles shown: those taken out are gone at once. */
    val lines: List<PlaylistLine>
        get() = (state as? Load.Ready)?.value.orEmpty().filterNot { it.entry in out }

    /** Play all: from the first title not finished, then each after it. None when it is empty. */
    fun playAll(): PlayRequest? = lines.takeIf { it.isNotEmpty() }?.let { playThrough(it, firstUnfinished(it)) }

    /** A long press: [line] leaves at once; Undo brings it back until the server is asked. */
    fun takeOut(line: PlaylistLine) {
        if (line.entry in out) return
        out += line.entry
        taken = line
        said = null
        waiting[line.entry] = scope.launch {
            delay(undoFor)
            if (taken == line) taken = null
            val asked = loaded(io) { core.removeFromPlaylist(id, line.entry) }
            waiting.remove(line.entry)
            when (asked) {
                is Load.Ready -> {
                    (state as? Load.Ready)?.let { now -> state = Load.Ready(now.value.filterNot { it.entry == line.entry }) }
                    out -= line.entry
                }
                is Load.Failed -> {
                    out -= line.entry
                    if (asked.signedOut) state = asked else said = Said(asked.why, (said?.count ?: 0) + 1)
                }
                Load.Loading -> {}
            }
        }
    }

    /** Undo: the last title taken out comes back where it was, and the server is never asked. */
    fun undo() {
        val line = taken ?: return
        waiting.remove(line.entry)?.cancel()
        out -= line.entry
        taken = null
    }

    /** The line was shown long enough. */
    fun dismiss(shown: Said) {
        if (said == shown) said = null
    }

    companion object {
        /** How long Undo is offered. */
        const val UNDO_MS = 5_000L
    }
}

/** A line of the sheet "Add to a playlist": [id] is null for a playlist being made. */
data class PickLine(val id: String?, val name: String, val checked: Boolean)

/**
 * The sheet "Add to a playlist" of one title: the playlists, checked when they hold it, and New
 * playlist. A press shows the check at once and asks the server; a refusal takes it back and says
 * why, as the desktop's menu does (`src/playlists.rs`, `Picker`).
 */
class PlaylistPicker(
    private val core: BobineCore,
    val item: String,
    /** The title is a series: it goes in as its episodes. */
    private val series: Boolean,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    private data class Making(val token: Int, val name: String, val id: String?)

    var choices by mutableStateOf<Load<List<PlaylistChoice>>>(Load.Loading)
        private set
    private val added = mutableStateListOf<String>()
    private val making = mutableStateListOf<Making>()
    private var made = 0

    /** What the last change put in, when it was more than the title: a series' episodes. */
    var told by mutableStateOf<String?>(null)
        private set

    /** Why the last change did not take. */
    var error by mutableStateOf<String?>(null)
        private set

    fun load() {
        choices = Load.Loading
        scope.launch { choices = loaded(io) { core.playlistChoices(item) } }
    }

    /** The playlists by name, then those being made, checked. */
    val lines: List<PickLine>
        get() = (choices as? Load.Ready)?.value.orEmpty().map { PickLine(it.id, it.name, it.holds || it.id in added) } +
            making.map { PickLine(it.id, it.name, true) }

    /** A press on the playlist [id]: checked at once. Nothing when it already holds the title. */
    fun pick(id: String) {
        val line = lines.firstOrNull { it.id == id } ?: return
        if (line.checked) return
        error = null
        told = null
        added += id
        scope.launch {
            when (val asked = loaded(io) { core.addToPlaylist(id, item, series) }) {
                is Load.Ready -> told = asked.value
                is Load.Failed -> {
                    added -= id
                    error = asked.why
                }
                Load.Loading -> {}
            }
        }
    }

    /** New playlist named [name]: its line shows at once, checked. Nothing for a name of only spaces. */
    fun make(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        error = null
        told = null
        val token = ++made
        making += Making(token, trimmed, null)
        scope.launch {
            when (val asked = loaded(io) { core.createPlaylist(trimmed, item, series) }) {
                is Load.Ready -> {
                    told = asked.value.told
                    val at = making.indexOfFirst { it.token == token }
                    if (at >= 0) making[at] = making[at].copy(id = asked.value.id)
                }
                is Load.Failed -> {
                    making.removeAll { it.token == token }
                    error = asked.why
                }
                Load.Loading -> {}
            }
        }
        return true
    }
}

/** What opens the sheet "Add to a playlist": the browser's core, its requests outliving the sheet. */
class Playlists(private val core: BobineCore, private val scope: CoroutineScope, private val io: CoroutineContext = Dispatchers.IO) {
    fun picker(item: String, series: Boolean) = PlaylistPicker(core, item, series, scope, io).apply { load() }
}

/** The playlists of the browser; none where there is no server. */
internal val LocalPlaylists = compositionLocalOf<Playlists?> { null }
