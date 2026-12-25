package org.bobine.app

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.EpisodeRow
import org.bobine.core.FilmPage
import org.bobine.core.Opens
import org.bobine.core.PlaylistLine
import org.bobine.core.WatchlistPage

/** What a title can be marked: a favourite of the server, watched, or in the watchlist (#338). */
enum class Mark { MyList, Watched, Watchlist }

/** The line said at the bottom when the server did not take a change; [count] tells two apart. */
data class Said(val line: String, val count: Int)

/** The marks the browser's pages and posters show and change: none where there is no server. */
internal val LocalMarks = compositionLocalOf<Marks?> { null }

/**
 * The marks a press changed, shown over what the pages and posters were given until a list asked
 * after the change says it itself, as the desktop's posters do (`src/poster_actions.rs`): a press
 * shows at once and asks the server; a refusal puts it back and says so in one line; a second
 * press while the first is on its way asks nothing. One for the browser, so that a page and the
 * Home under it agree.
 */
class Marks(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    private data class Key(val id: String, val mark: Mark)

    /**
     * A change: what it shows, what was shown before it, whether the server is being asked, and
     * when; [refused] once the server did not take it.
     */
    private data class Change(val on: Boolean, val before: Boolean, val pending: Boolean, val at: Long, val refused: Boolean = false)

    private val changed = mutableStateMapOf<Key, Change>()

    /** Goes up at each change: a list asked later is newer than the change. */
    @Volatile
    private var clock = 0L

    var said by mutableStateOf<Said?>(null)
        private set

    /**
     * The films and series of the watchlist (#358), as last read with what was pressed here since,
     * as the core keeps them: the posters' bookmarks. Null while unknown, and with none chosen.
     */
    var watchlist by mutableStateOf<Set<String>?>(null)
        private set

    /**
     * The watchlist read at [asked] holds [page]'s titles; null, none is chosen, or which is not
     * known yet. A press the server took after it was asked may not be in it: it stays.
     */
    fun heardWatchlist(asked: Long, page: WatchlistPage?) {
        val ids = page?.let { (it.toWatch + it.watched).mapTo(HashSet<String>()) { card -> card.id } }
        if (ids != null) {
            for ((key, change) in changed) {
                if (key.mark != Mark.Watchlist || change.pending || change.refused || change.at <= asked) continue
                if (change.on) ids += key.id else ids -= key.id
            }
        }
        watchlist = ids
    }

    /** The watchlist's page took [id] out of it, and the server agreed: its bookmark leaves too. */
    fun leftWatchlist(id: String) {
        changed[Key(id, Mark.Watchlist)] = Change(on = false, before = true, pending = false, at = ++clock)
        watchlist = watchlist?.minus(id)
    }

    /** Whether [id] shows [mark], [listed] being what its list or page says. */
    fun shown(id: String, mark: Mark, listed: Boolean): Boolean = changed[Key(id, mark)]?.on ?: listed

    /** Whether [card] shows watched; false when its list does not say. */
    fun watched(card: Card): Boolean = card.watched?.let { shown(card.key, Mark.Watched, it) } == true

    /**
     * Whether [card] has left Continue watching and Next up: marked watched by a press here. The
     * server's own watched mark does not take it out: a title watched before and started again
     * is listed watched and in progress.
     */
    fun left(card: Card): Boolean = changed[Key(card.key, Mark.Watched)]?.let { it.on && !it.refused } == true

    /** Whether a press here marked [id] watched or unwatched, and the server did not refuse it. */
    fun pressed(id: String): Boolean = changed[Key(id, Mark.Watched)]?.refused == false

    /** Whether the server is being asked to change [mark] of [id]. */
    fun pending(id: String, mark: Mark): Boolean = changed[Key(id, mark)]?.pending == true

    /** A press on Watched of [id], whose list says [listed]. False when one is on its way. */
    fun toggleWatched(id: String, listed: Boolean): Boolean =
        toggle(Mark.Watched, listOf(id to shown(id, Mark.Watched, listed)), !shown(id, Mark.Watched, listed)) {
            core.setWatched(id, it)
        }

    /** A press on Favorite of [id], whose list says [listed]. False when one is on its way. */
    fun toggleListed(id: String, listed: Boolean): Boolean =
        toggle(Mark.MyList, listOf(id to shown(id, Mark.MyList, listed)), !shown(id, Mark.MyList, listed)) {
            core.setFavourite(id, it)
        }

    /**
     * A press on Watchlist of the film or the series [id], [listed] in it or not: it goes in or
     * out at once; one [watched] goes in to be watched again. False when one is on its way.
     */
    fun toggleWatchlist(id: String, listed: Boolean, watched: Boolean): Boolean =
        toggle(Mark.Watchlist, listOf(id to shown(id, Mark.Watchlist, listed)), !shown(id, Mark.Watchlist, listed)) {
            core.setInWatchlist(id, it, watched)
        }

    /** Whether every one of [episodes] shows watched: Mark season as unwatched, then. */
    fun allWatched(episodes: List<EpisodeRow>): Boolean =
        episodes.isNotEmpty() && episodes.all { shown(it.id, Mark.Watched, it.watched) }

    /**
     * Mark season as watched, or unwatched when each of its [episodes] is: they all show it at
     * once, and the server is asked once, for the [season] (it marks each episode with it).
     */
    fun toggleSeason(season: String, episodes: List<EpisodeRow>): Boolean {
        val wanted = !allWatched(episodes)
        return toggle(Mark.Watched, episodes.map { it.id to shown(it.id, Mark.Watched, it.watched) }, wanted) {
            core.setWatched(season, it)
        }
    }

    /**
     * Shows [wanted] at once on [titles] (each with what it shows now), then [ask]s the server off
     * the main thread. Nothing, and false, when one of them is already on its way.
     */
    private fun toggle(mark: Mark, titles: List<Pair<String, Boolean>>, wanted: Boolean, ask: (Boolean) -> Unit): Boolean {
        val keys = titles.map { (id, _) -> Key(id, mark) }
        if (keys.isEmpty() || keys.any { changed[it]?.pending == true }) return false
        val at = ++clock
        titles.forEach { (id, now) -> changed[Key(id, mark)] = Change(on = wanted, before = now, pending = true, at = at) }
        scope.launch {
            val taken = try {
                withContext(io) { ask(wanted) }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: Exception) {
                false
            }
            answered(keys, taken)
        }
        return true
    }

    /** The server answered: a refusal puts each title back and says so. */
    private fun answered(keys: List<Key>, taken: Boolean) {
        // A list asked while the server was changing it may not say the change yet.
        val at = ++clock
        keys.forEach { key ->
            val change = changed[key] ?: return@forEach
            changed[key] = change.copy(on = if (taken) change.on else change.before, pending = false, at = at, refused = !taken)
            // Taken, it is the watchlist's now, when a list later says nothing of the press.
            if (taken && key.mark == Mark.Watchlist) watchlist = watchlist?.let { if (change.on) it + key.id else it - key.id }
        }
        if (!taken) said = Said(FAILED, (said?.count ?: 0) + 1)
    }

    /** The line was shown long enough. */
    fun dismiss(shown: Said) {
        if (said == shown) said = null
    }

    /** The time a list is asked at: what it says, once it comes, is newer than the changes made before. */
    fun stamp(): Long = clock

    /**
     * A list or a page asked at [asked] holds [ids]: what it says of them takes over the changes
     * made before it was asked; one made since, or still on its way, is kept.
     */
    fun heard(asked: Long, ids: Collection<String>) {
        for (id in ids) {
            for (mark in Mark.entries) {
                val key = Key(id, mark)
                val change = changed[key] ?: continue
                if (!change.pending && change.at <= asked) changed.remove(key)
            }
        }
    }

    /** The cards a list asked at [asked] gave. */
    fun heardCards(asked: Long, cards: List<Card>) = heard(asked, cards.map { it.key })

    companion object {
        const val FAILED = "The server did not answer. Nothing was saved."
    }
}

/**
 * Whether [card] shows its heart (#327): a favourite, as its list says, or as a press here made it
 * until the server answers; none when its list does not say.
 */
fun Marks?.favourite(card: Card): Boolean = card.favourite?.let { favourite(card.key, it) } == true

/** Whether [episode] shows its heart, on its series' page (#327). */
fun Marks?.favourite(episode: EpisodeRow): Boolean = favourite(episode.id, episode.favourite)

/** Whether a playlist's [line] shows its heart (#327). */
fun Marks?.favourite(line: PlaylistLine): Boolean = line.favourite?.let { favourite(line.id, it) } == true

private fun Marks?.favourite(id: String, listed: Boolean): Boolean = this?.shown(id, Mark.MyList, listed) ?: listed

/**
 * Whether [card] shows its bookmark (#358): a film or a series of the watchlist, as last read or as
 * a press here made it until the server answers; never an episode's card, which stands for its
 * series, and none while the watchlist is not known or none is chosen.
 */
fun Marks?.inWatchlist(card: Card): Boolean = card.key == card.id && inWatchlist(card.id)

/** Whether a playlist's [line] shows its bookmark (#358): a film only, an episode never. */
fun Marks?.inWatchlist(line: PlaylistLine): Boolean = line.opens == Opens.Film && inWatchlist(line.id)

private fun Marks?.inWatchlist(id: String): Boolean {
    val held = this?.watchlist ?: return false
    return shown(id, Mark.Watchlist, id in held)
}

/** How far [card] shows watched: the bar on its poster, Resume in its sheet. */
fun Marks?.progress(card: Card): Float? = progress(card.key, card.progress)

/** How far [film] shows watched: Resume on its page. */
fun Marks?.progress(film: FilmPage): Float? = progress(film.id, film.progress)

/** How far [episode] shows watched, on its series' page. */
fun Marks?.progress(episode: EpisodeRow): Float? = progress(episode.id, episode.progress)

/** How far a playlist's [line] shows watched. */
fun Marks?.progress(line: PlaylistLine): Float? = progress(line.id, line.progress)

/**
 * The progress the server [listed] for [id], watched or not (a title watched before can be
 * started again), until a press here marks it watched or unwatched: either starts it over on the
 * server.
 */
private fun Marks?.progress(id: String, listed: Float?): Float? = if (this?.pressed(id) == true) null else listed
