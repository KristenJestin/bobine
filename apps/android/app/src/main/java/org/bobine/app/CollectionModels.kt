package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.CollectionCard
import org.bobine.core.CollectionPage
import org.bobine.core.Picture

/**
 * Every collection of the server (#240). The grid shows from one request; a collection with no
 * picture of its own then asks for its first film's, which shows when it comes. One that cannot
 * be had leaves the card with its initial.
 */
class CollectionsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var state by mutableStateOf<Load<List<CollectionCard>>>(Load.Loading)
        private set
    private val firstFilms = mutableStateMapOf<String, Picture>()

    fun load() {
        state = Load.Loading
        scope.launch {
            val found = loaded(io) { core.collections() }
            state = found
            if (found is Load.Ready) {
                found.value.filter { it.poster == null }.forEach { bare ->
                    scope.launch {
                        val poster = loaded(io) { core.collectionPoster(bare.id) }
                        if (poster is Load.Ready) poster.value?.let { firstFilms[bare.id] = it }
                    }
                }
            }
        }
    }

    /** The collection's own poster, else its first film's once it came. */
    fun poster(card: CollectionCard): Picture? = card.poster ?: firstFilms[card.id]
}

/** A collection's page: its backdrop, name, overview, and its films by year. */
class CollectionModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<CollectionPage>>(Load.Loading)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            val at = marks?.stamp() ?: 0L
            state = loaded(io) { core.collection(id) }.also { page -> if (page is Load.Ready) marks?.heardCards(at, page.value.films) }
        }
    }
}
