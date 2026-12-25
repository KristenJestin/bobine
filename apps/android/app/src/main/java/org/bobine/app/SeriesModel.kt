package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.EpisodeRow
import org.bobine.core.SeasonRow
import org.bobine.core.SeriesPage
import org.bobine.core.UpcomingEpisode

/**
 * A series' page: its seasons, the episodes of the one chosen. It opens on the season of the
 * episode to watch next, else on the first.
 */
class SeriesModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the page shows over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
    /** The season shown first: a notification's, else the next episode's, else the first. */
    private val opening: String? = null,
) {
    var state by mutableStateOf<Load<SeriesPage>>(Load.Loading)
        private set
    var season by mutableStateOf<String?>(null)
        private set
    var episodes by mutableStateOf<Load<List<EpisodeRow>>>(Load.Loading)
        private set

    /**
     * The episodes to come (#355), asked once the page shows, at each opening and refresh, and kept
     * through a change of season; none while unknown.
     */
    var upcoming by mutableStateOf<List<UpcomingEpisode>>(emptyList())
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            val page = page()
            state = page
            if (page is Load.Ready) {
                val first = opening ?: page.value.next?.season ?: page.value.seasons.firstOrNull()?.id
                if (first != null) show(first) else episodes = Load.Ready(emptyList())
                askUpcoming()
            }
        }
    }

    /** Asked again, back from the player: the page stays as it is until the server answers. */
    fun refresh() {
        scope.launch {
            (page() as? Load.Ready)?.let {
                state = it
                askUpcoming()
            }
            val shown = season ?: return@launch
            val found = episodesOf(shown)
            if (found is Load.Ready && season == shown) episodes = found
        }
    }

    /** Shows [season]'s episodes; the season shown is asked again only after it failed. */
    fun choose(season: String) {
        if (season == this.season && episodes !is Load.Failed) return
        show(season)
    }

    /** Asked apart from the page, which never waits for it; a failure shows nothing. */
    private fun askUpcoming() {
        scope.launch { upcoming = (loaded(io) { core.upcomingEpisodes(id) } as? Load.Ready)?.value.orEmpty() }
    }

    /** Shows [season]'s episodes. */
    private fun show(season: String) {
        this.season = season
        episodes = Load.Loading
        scope.launch {
            val found = episodesOf(season)
            if (this@SeriesModel.season == season) episodes = found
        }
    }

    /**
     * Whether the watchlist holds the series (#338), asked with the page: its button shows with it;
     * null with no watchlist chosen, or when it cannot be had.
     */
    var inWatchlist by mutableStateOf<Boolean?>(null)
        private set

    private suspend fun page(): Load<SeriesPage> {
        val at = marks?.stamp() ?: 0L
        scope.askInWatchlist(core, id, io, inWatchlist) { inWatchlist = it }
        return loaded(io) { core.series(id) }.also {
            // Its similar titles' posters too, as a row of the Home's.
            if (it is Load.Ready) marks?.heard(at, listOf(id) + it.value.similar.map { card -> card.key })
        }
    }

    private suspend fun episodesOf(season: String): Load<List<EpisodeRow>> {
        val at = marks?.stamp() ?: 0L
        return loaded(io) { core.episodes(id, season) }.also { found ->
            if (found is Load.Ready) marks?.heard(at, found.value.map { it.id })
        }
    }
}

/** A season's line in the Download sheet: `10 episodes`, nothing when the server did not say. */
internal fun seasonCount(episodes: Int?): String? = when (episodes) {
    null -> null
    1 -> "1 episode"
    else -> "$episodes episodes"
}

/**
 * The words of a series' main button for [episode]: `Resume S2 · E1`, `Play S1 · E1`, or
 * `Play again S1 · E1` when it is watched and not started again; as the desktop's `play_label`.
 */
internal fun seriesPlayLabel(episode: EpisodeRow): String {
    val play = when {
        episode.progress != null -> "Resume"
        episode.watched -> "Play again"
        else -> "Play"
    }
    val place = episode.place()
    return if (place.isEmpty()) play else "$play $place"
}

/**
 * A line of a season's episodes to come (#355): its [words] at the left, its [day] at the right
 * (none on the next season's line, whose words hold it), and the sentence a screen reader says.
 */
internal data class UpcomingLine(val words: String, val day: String?, val said: String)

/**
 * The lines of the season [shown]'s episodes to come: its own, `5. Slack Water` (`Episode 5` with
 * no title known), then, on the last season the server holds, the next season's first date, as
 * no season tab is made for it. None while the season's number is unknown.
 */
internal fun upcomingLines(upcoming: List<UpcomingEpisode>, seasons: List<SeasonRow>, shown: String?): List<UpcomingLine> {
    val season = seasons.firstOrNull { it.id == shown } ?: return emptyList()
    val number = season.number ?: return emptyList()
    val own = upcoming.filter { it.season == number }.map { episode ->
        val words = episode.title?.let { "${episode.number}. $it" } ?: "Episode ${episode.number}"
        UpcomingLine(words, episode.day, listOfNotNull("Episode ${episode.number}", episode.title, episode.day).joinToString(", "))
    }
    val next = upcoming.firstOrNull { it.season > number }?.takeIf { seasons.last().id == season.id }
    return own + listOfNotNull(next?.let { UpcomingLine("Season ${it.season} · ${it.day}", null, "Season ${it.season}, ${it.day}") })
}

/**
 * Whether the episodes to come wait before taking their place, the list's [visible] keys in order:
 * while what is under them is on the screen with something above them, it would move under the
 * viewer's eyes. Once it is the first shown, the list keeps it in place itself. Not [scrolled], the
 * page has just opened: a short season shows its cast at once, and waiting would never end.
 */
internal fun holdsUpcoming(visible: List<Any>, scrolled: Boolean): Boolean =
    scrolled && visible.indexOfFirst { it == UNDER_UPCOMING || it == SIMILAR } > 0

/** The key of the part under the episodes to come: the cast. */
internal const val UNDER_UPCOMING = "cast"

/** The key of the similar titles (#374), the page's last item. */
internal const val SIMILAR = "similar"
