package org.bobine.app

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.Lists
import org.bobine.core.PlaylistChoice
import org.bobine.core.PlaylistLine

// My list and the playlists (#237): not there yet.

const val MY_LIST_EMPTY = "Films and series you add to My list show here."
const val PLAYLIST_EMPTY = "Add a movie, a series or an episode from its page."

class ListsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val marks: Marks? = null,
) {
    var state by mutableStateOf<Load<Lists>>(Load.Loading)
        private set

    fun load() {}

    fun refresh() {}

    fun myList(lists: Lists): List<Card> = lists.myList
}

fun titles(count: Int): String = ""

fun watchedLine(line: PlaylistLine): String? = null

fun playThrough(lines: List<PlaylistLine>, from: Int): PlayRequest = PlayRequest(lines[from].id)

fun firstUnfinished(lines: List<PlaylistLine>): Int = 0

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
    var taken by mutableStateOf<PlaylistLine?>(null)
        private set
    var said by mutableStateOf<Said?>(null)
        private set

    fun load() {}

    fun refresh() {}

    val lines: List<PlaylistLine> get() = emptyList()

    fun playAll(): PlayRequest? = null

    fun takeOut(line: PlaylistLine) {}

    fun undo() {}

    companion object {
        const val UNDO_MS = 5_000L
    }
}

data class PickLine(val id: String?, val name: String, val checked: Boolean)

class PlaylistPicker(
    private val core: BobineCore,
    val item: String,
    private val series: Boolean,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var choices by mutableStateOf<Load<List<PlaylistChoice>>>(Load.Loading)
        private set
    var told by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun load() {}

    val lines: List<PickLine> get() = emptyList()

    fun pick(id: String) {}

    fun make(name: String): Boolean = false
}

internal val LocalPlaylists = compositionLocalOf<Playlists?> { null }

class Playlists(private val core: BobineCore, private val scope: CoroutineScope)
