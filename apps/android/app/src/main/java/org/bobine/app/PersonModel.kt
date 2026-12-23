package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.PersonPage

/** A person's page (#240): their films then their series on this server, the newest first. */
class PersonModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the posters show over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<PersonPage>>(Load.Loading)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            val at = marks?.stamp() ?: 0L
            state = loaded(io) { core.person(id) }.also { page ->
                if (page is Load.Ready) marks?.heardCards(at, page.value.films + page.value.series)
            }
        }
    }
}
