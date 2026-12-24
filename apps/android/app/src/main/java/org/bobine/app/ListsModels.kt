package org.bobine.app

import android.content.SharedPreferences
import java.text.Collator
import java.util.Locale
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
import org.bobine.core.Opens
import org.bobine.core.PlaylistCard
import org.bobine.core.PlaylistChoice
import org.bobine.core.PlaylistLine

// The Favorites (the server's favourites) and the playlists (#237, #294): the desktop's Lists
// (#60), whose words and rules the core keeps (`crates/bobine-mobile/src/lists.rs`).

/** What the Favorites say when they hold nothing, and how to fill them. */
const val MY_LIST_EMPTY = "Films, series and episodes you add to Favorites show here."
const val MY_LIST_HOW = "Press Favorite on a film's or a series' page, or long-press a poster or an episode and choose Add to Favorites."

/** What a part of the Favorites says when it holds nothing, and how to fill it (#285). */
const val FILMS_EMPTY = "No film in Favorites yet."
const val FILMS_HOW = "Press Favorite on a film's page, or long-press its poster and choose Add to Favorites."
const val SERIES_EMPTY = "No series in Favorites yet."
const val SERIES_HOW = "Press Favorite on a series' page, or long-press its poster and choose Add to Favorites."
const val EPISODES_EMPTY = "No episode in Favorites yet."
const val EPISODES_HOW = "Long-press an episode and choose Add to Favorites."

/** The Favorites' page shows no heart on its posters: everything there is one (#327). */
const val FAVORITES_HEARTS = false

/** What the page of the playlists says when there is none, and how to make one. */
const val PLAYLISTS_EMPTY = "No playlist yet."
const val PLAYLISTS_HOW = "Long-press a poster or an episode, choose Add to a playlist, then New playlist."

/** What a playlist's page says when it holds nothing: the desktop's words. */
const val PLAYLIST_EMPTY = "Add a film, a series or an episode from its page."

/** A part of the Favorites (#285, #327): their films, series and episodes together, or apart. */
enum class ListPart(val label: String) {
    All("All"),
    Films("Films"),
    Series("Series"),
    Episodes("Episodes"),
}

/** How a part of the Favorites is sorted: [label] in the sheet, [line] under the parts. */
enum class ListSort(val label: String, val line: String) {
    Added("Last added", "Last added first"),
    Title("Title", "Title, A to Z"),
    Year("Year", "Newest first"),
}

/** The playlists' sorts: a playlist has no year. */
val PLAYLIST_SORTS = listOf(ListSort.Added, ListSort.Title)

/** The sorts a part offers. */
fun ListPart.sorts(): List<ListSort> = ListSort.entries

/** What an empty part says, and how to fill it. */
fun ListPart.empty(): Pair<String, String> = when (this) {
    ListPart.All -> MY_LIST_EMPTY to MY_LIST_HOW
    ListPart.Films -> FILMS_EMPTY to FILMS_HOW
    ListPart.Series -> SERIES_EMPTY to SERIES_HOW
    ListPart.Episodes -> EPISODES_EMPTY to EPISODES_HOW
}

/** The page a favourite's card opens (#327): an episode's opens its series on its season. */
fun Card.favoritePage(): Page = if (key != id && opens == Opens.Series) Page.Series(id, season = season) else page()

/** Titles as a library sorts them: case and accents aside. */
private fun byTitle(): Comparator<String> {
    val collator = Collator.getInstance(Locale.ROOT).apply { strength = Collator.PRIMARY }
    return Comparator { a, b -> collator.compare(a, b) }
}

/** [cards] of [part] in the order [sort]; the core's order is the last added first, which ties keep. */
fun arranged(cards: List<Card>, part: ListPart, sort: ListSort): List<Card> {
    val shown = when (part) {
        ListPart.Films -> cards.filter { it.opens == Opens.Film }
        // An episode's card opens its series too, but is keyed by the episode.
        ListPart.Series -> cards.filter { it.opens == Opens.Series && it.key == it.id }
        ListPart.Episodes -> cards.filter { it.key != it.id }
        ListPart.All -> cards
    }
    return when (sort) {
        ListSort.Added -> shown
        ListSort.Title -> shown.sortedWith(compareBy(byTitle()) { it.sortTitle ?: it.title })
        ListSort.Year -> shown.sortedWith(compareBy(nullsLast(reverseOrder<Int>())) { it.year })
    }
}

/** The playlists in the order [sort]: by name, or the last made first. */
fun arranged(playlists: List<PlaylistCard>, sort: ListSort): List<PlaylistCard> = when (sort) {
    ListSort.Title -> playlists.sortedWith(compareBy(byTitle()) { it.name })
    ListSort.Added, ListSort.Year -> playlists.sortedWith(compareBy(nullsLast(reverseOrder<Long>())) { it.added })
}

/** The part and the sorts the Favorites and the playlists show, kept from one start of the app to the next. */
interface ListsChoice {
    var part: ListPart

    /** The films' and series' sort. */
    var sort: ListSort

    /** The playlists' own: by name or the last made first. */
    var playlistSort: ListSort
}

/** Kept while the app lives: the tests. */
class MemoryListsChoice : ListsChoice {
    override var part = ListPart.All
    override var sort = ListSort.Added
    override var playlistSort = ListSort.Added
}

/** Kept in the app's preferences `lists`; a part no longer offered (Playlists, #294) reads as All. */
class SharedListsChoice(private val preferences: SharedPreferences) : ListsChoice {
    override var part: ListPart
        get() = ListPart.entries.firstOrNull { it.name == preferences.getString(PART, null) } ?: ListPart.All
        set(value) = preferences.edit().putString(PART, value.name).apply()

    override var sort: ListSort
        get() = ListSort.entries.firstOrNull { it.name == preferences.getString(SORT, null) } ?: ListSort.Added
        set(value) = preferences.edit().putString(SORT, value.name).apply()

    override var playlistSort: ListSort
        get() = PLAYLIST_SORTS.firstOrNull { it.name == preferences.getString(PLAYLIST_SORT, null) } ?: ListSort.Added
        set(value) = preferences.edit().putString(PLAYLIST_SORT, value.name).apply()

    companion object {
        const val NAME = "lists"
        private const val PART = "part"
        private const val SORT = "sort"
        private const val PLAYLIST_SORT = "playlist-sort"
    }
}

/**
 * The Favorites' page: one of their parts (#285), the last added first unless the viewer sorts
 * them otherwise. The favourites alone are asked (#294).
 */
class ListsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
    private val choice: ListsChoice = MemoryListsChoice(),
) {
    var state by mutableStateOf<Load<List<Card>>>(Load.Loading)
        private set
    private var refreshing: Job? = null

    var part by mutableStateOf(choice.part)
        private set

    /** The sort of the films and series. */
    var sorted by mutableStateOf(choice.sort)
        private set

    fun show(part: ListPart) {
        this.part = part
        choice.part = part
    }

    fun sortBy(sort: ListSort) {
        sorted = sort
        choice.sort = sort
    }

    /** The cards of the part shown, in its order. */
    fun cards(favourites: List<Card>): List<Card> = arranged(myList(favourites), part, sorted)

    fun load() {
        state = Load.Loading
        scope.launch { state = asked() }
    }

    /**
     * Asks again while the page stays shown: back on it from a page, or the app back from another.
     * A title made a favourite elsewhere is there then; a failure keeps what is shown.
     */
    fun refresh() {
        if (state !is Load.Ready || refreshing?.isActive == true) return
        refreshing = scope.launch {
            val now = asked()
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
        }
    }

    /** The favourites shown: one taken out since the page was asked has left it. */
    fun myList(favourites: List<Card>): List<Card> = favourites.filter { marks?.shown(it.key, Mark.MyList, true) != false }

    private suspend fun asked(): Load<List<Card>> {
        val at = marks?.stamp() ?: 0L
        return loaded(io) { core.myList() }.also { if (it is Load.Ready) marks?.heardCards(at, it.value) }
    }
}

/** Every playlist, in the order the viewer chose (#294): See all of the Home's row. */
class PlaylistsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val choice: ListsChoice = MemoryListsChoice(),
) {
    var state by mutableStateOf<Load<List<PlaylistCard>>>(Load.Loading)
        private set
    private var refreshing: Job? = null

    /** Their sort: by name, or the last made first; kept with the Favorites' choice. */
    var sorted by mutableStateOf(choice.playlistSort)
        private set

    /** The playlists, in their order. */
    val shown: List<PlaylistCard>
        get() = (state as? Load.Ready)?.value?.let { arranged(it, sorted) }.orEmpty()

    /** Sorts them by [sort]; nothing for a sort a playlist has not (its year). */
    fun sortBy(sort: ListSort) {
        if (sort !in PLAYLIST_SORTS) return
        sorted = sort
        choice.playlistSort = sort
    }

    fun load() {
        state = Load.Loading
        scope.launch { state = loaded(io) { core.playlists() } }
    }

    /** Asked again, back on the page: a playlist made meanwhile is there; a failure keeps what is shown. */
    fun refresh() {
        if (state !is Load.Ready || refreshing?.isActive == true) return
        refreshing = scope.launch {
            val now = loaded(io) { core.playlists() }
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) state = now
        }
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

    /**
     * The lines taken out whose Undo has not passed, or whose answer has not come: by their key in
     * [keyed], as Jellyfin gives a title twice the same place (#333).
     */
    private val out = mutableStateListOf<String>()
    private val waiting = mutableMapOf<String, Job>()

    /** The last title taken out, while Undo can bring it back. */
    var taken by mutableStateOf<PlaylistLine?>(null)
        private set
    private var takenKey: String? = null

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

    /** The server's lines, each with its key, a title twice keyed apart ([keyedOnce]). */
    private val keyed: List<Pair<String, PlaylistLine>>
        get() = (state as? Load.Ready)?.value.orEmpty().let { all -> keyedOnce(all.map { it.entry }).zip(all) }

    /** The lines shown, by their key: those taken out are gone at once. */
    val shown: List<Pair<String, PlaylistLine>>
        get() = keyed.filterNot { (key) -> key in out }

    /** The titles shown: those taken out are gone at once. */
    val lines: List<PlaylistLine>
        get() = shown.map { it.second }

    /** Play all: from the first title not finished, then each after it. None when it is empty. */
    fun playAll(): PlayRequest? = lines.takeIf { it.isNotEmpty() }?.let { playThrough(it, firstUnfinished(it)) }

    /**
     * A long press: [line], one of [lines] (that very one, when a title is there twice), leaves at
     * once; Undo brings it back until the server is asked.
     */
    fun takeOut(line: PlaylistLine) {
        val shown = shown
        val at = shown.indexOfFirst { it.second === line }.takeIf { it >= 0 } ?: shown.indexOfFirst { it.second == line }
        if (at < 0) return
        takeOut(shown[at].first, line)
    }

    /** A long press on the line of [key]: it leaves at once; Undo brings it back until the server is asked. */
    fun takeOut(key: String, line: PlaylistLine) {
        if (key in out) return
        out += key
        taken = line
        takenKey = key
        said = null
        waiting[key] = scope.launch {
            delay(undoFor)
            if (takenKey == key) {
                taken = null
                takenKey = null
            }
            val asked = loaded(io) { core.removeFromPlaylist(id, line.entry) }
            waiting.remove(key)
            when (asked) {
                is Load.Ready -> {
                    // Jellyfin takes out every line of the place asked: a title twice goes twice.
                    (state as? Load.Ready)?.let { now -> state = Load.Ready(now.value.filterNot { it.entry == line.entry }) }
                    out -= key
                }
                is Load.Failed -> {
                    out -= key
                    if (asked.signedOut) state = asked else said = Said(asked.why, (said?.count ?: 0) + 1)
                }
                Load.Loading -> {}
            }
        }
    }

    /** Undo: the last title taken out comes back where it was, and the server is never asked. */
    fun undo() {
        val key = takenKey ?: return
        waiting.remove(key)?.cancel()
        out -= key
        taken = null
        takenKey = null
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
