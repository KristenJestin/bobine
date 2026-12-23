package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.SeerrCard
import org.bobine.core.SeerrCheck
import org.bobine.core.SeerrKind
import org.bobine.core.SeerrRequest
import org.bobine.core.SeerrShelf
import org.bobine.core.SeerrTitle

// Seerr (#246): the desktop's Discover and request pages, its words, over the core's records.

/** The page a card of Seerr opens: the library's own when the server holds the title, else its request page. */
internal fun SeerrCard.page(): Page = Page.Request(kind, tmdb, title)

/** The library's page of a title's request page, when the server holds it: "Open in library". */
internal fun SeerrTitle.libraryPage(): Page? = null

/**
 * Seerr's card of the Settings: its address, its API key, Save and Test, and what they found. The
 * key is the field's text while it is typed, handed to the core once, and emptied as soon as Seerr
 * accepted it: a key kept never comes back to the screen, the field only says one is saved.
 */
class SeerrSettingsModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var address by mutableStateOf("")

    /** The key being typed; empty once saved. */
    var key by mutableStateOf("")

    /** A key is kept: the field says so, without it. */
    var keySaved by mutableStateOf(false)
        private set

    /** What Save or Test said last: `Connected to Seerr 2.7.3.`, or why not. */
    var said by mutableStateOf<String?>(null)
        private set

    /** [said] is a failure. */
    var failed by mutableStateOf(false)
        private set

    /** Whom the requests go as, when no Seerr user is the viewer. */
    var ownerLine by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    /** Not done yet: the red run of #246's tests. */
    fun load() {}

    fun save() {}

    fun test() {}

    /** Says what it is, never what it holds. */
    override fun toString() = "SeerrSettingsModel"
}

/** Discover: Seerr's rows, then the viewer's requests at the end. */
class DiscoverModel(
    private val core: BobineCore,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var rows by mutableStateOf<Load<List<SeerrShelf>>>(Load.Loading)
        private set
    var mine by mutableStateOf<Load<List<SeerrRequest>>>(Load.Loading)
        private set

    /** Not done yet: the red run of #246's tests. */
    fun load() {}

    fun refresh() {}
}

/**
 * A title's page, to request it: a film at once, a series by the seasons checked (all of them at
 * first). What was asked shows as asked at once; a refusal says why under the button.
 */
class RequestModel(
    private val core: BobineCore,
    val kind: SeerrKind,
    val tmdb: Long,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
) {
    var state by mutableStateOf<Load<SeerrTitle>>(Load.Loading)
        private set

    /** The seasons checked. */
    var chosen by mutableStateOf<Set<Int>>(emptySet())
        private set
    var asking by mutableStateOf(false)
        private set

    /** Why the last request was refused. */
    var error by mutableStateOf<String?>(null)
        private set

    /** Not done yet: the red run of #246's tests. */
    fun load() {}

    fun toggle(season: Int) {}

    val button: String get() = ""

    fun request() {}
}
