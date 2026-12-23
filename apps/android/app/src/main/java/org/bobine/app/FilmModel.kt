package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.FilmPage

/** A film's page, and the version whose tracks it shows. */
class FilmModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the page shows over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<FilmPage>>(Load.Loading)
        private set
    var version by mutableStateOf(0)

    fun load() {
        state = Load.Loading
        scope.launch { state = asked() }
    }

    /** Asked again, back from the player: the page stays as it is until the server answers. */
    fun refresh() {
        scope.launch { (asked() as? Load.Ready)?.let { state = it } }
    }

    private suspend fun asked(): Load<FilmPage> {
        val at = marks?.stamp() ?: 0L
        return loaded(io) { core.film(id) }.also { if (it is Load.Ready) marks?.heard(at, listOf(id)) }
    }
}
