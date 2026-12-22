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
import org.bobine.core.SeriesPage

/**
 * A series' page: its seasons, the episodes of the one chosen. It opens on the season of the
 * episode to watch next, else on the first.
 */
class SeriesModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The season shown first: a notification's, else the next episode's, else the first. */
    private val opening: String? = null,
) {
    var state by mutableStateOf<Load<SeriesPage>>(Load.Loading)
        private set
    var season by mutableStateOf<String?>(null)
        private set
    var episodes by mutableStateOf<Load<List<EpisodeRow>>>(Load.Loading)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            val page = loaded(io) { core.series(id) }
            state = page
            if (page is Load.Ready) {
                val first = opening ?: page.value.next?.season ?: page.value.seasons.firstOrNull()?.id
                if (first != null) choose(first) else episodes = Load.Ready(emptyList())
            }
        }
    }

    /** Asked again, back from the player: the page stays as it is until the server answers. */
    fun refresh() {
        scope.launch {
            (loaded(io) { core.series(id) } as? Load.Ready)?.let { state = it }
            val shown = season ?: return@launch
            val found = loaded(io) { core.episodes(id, shown) }
            if (found is Load.Ready && season == shown) episodes = found
        }
    }

    /** Shows [season]'s episodes; the season shown is asked again only after it failed. */
    fun choose(season: String) {
        if (season == this.season && episodes !is Load.Failed) return
        this.season = season
        episodes = Load.Loading
        scope.launch {
            val found = loaded(io) { core.episodes(id, season) }
            if (this@SeriesModel.season == season) episodes = found
        }
    }
}
