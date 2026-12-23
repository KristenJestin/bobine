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
internal fun SeerrCard.page(): Page = libraryPage(kind, inLibrary) ?: Page.Request(kind, tmdb, title)

private fun libraryPage(kind: SeerrKind, item: String?): Page? = item?.let { if (kind == SeerrKind.Movie) Page.Film(it) else Page.Series(it) }

/** The library's page of a title's request page, when the server holds it: "Open in library". */
internal fun SeerrTitle.libraryPage(): Page? = libraryPage(kind, inLibrary)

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

    /** The address and whether a key is kept, as the core keeps them. */
    fun load() {
        scope.launch {
            runCatching { withContext(io) { core.seerrSettings() } }.onSuccess {
                address = it.address.orEmpty()
                keySaved = it.keySaved
            }
        }
    }

    /**
     * Save: the address and the key typed are tested, and kept when Seerr accepts them. Both fields
     * emptied forget Seerr.
     */
    fun save() {
        val typedKey = key.trim().ifEmpty { null }
        val typedAddress = address.trim()
        if (typedAddress.isEmpty() && typedKey == null) {
            forget()
            return
        }
        checking({ core.saveSeerr(typedAddress, typedKey) }) {
            key = ""
            load()
        }
    }

    /** Test: the Seerr kept, asked again. */
    fun test() = checking({ core.testSeerr() }) {}

    private fun forget() {
        if (busy) return
        busy = true
        scope.launch {
            val forgot = runCatching { withContext(io) { core.forgetSeerr() } }
            busy = false
            ownerLine = null
            forgot.fold(
                {
                    keySaved = false
                    said = null
                    failed = false
                },
                { failure ->
                    said = (failure as? CoreException)?.message ?: "Seerr could not be forgotten."
                    failed = true
                },
            )
        }
    }

    private fun checking(call: () -> SeerrCheck, then: () -> Unit) {
        if (busy) return
        busy = true
        said = null
        failed = false
        ownerLine = null
        scope.launch {
            val checked = runCatching { withContext(io) { call() } }
            busy = false
            checked.fold(
                { check ->
                    said = check.line
                    ownerLine = check.ownerLine
                    then()
                },
                { failure ->
                    said = (failure as? CoreException)?.message ?: "Seerr cannot be reached."
                    failed = true
                },
            )
        }
    }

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

    fun load() {
        rows = Load.Loading
        mine = Load.Loading
        scope.launch { rows = loaded(io) { core.seerrDiscover() } }
        scope.launch { mine = loaded(io) { core.seerrRequests() } }
    }

    /** Back from a title's page: what was asked shows, what is shown stays when Seerr fails. */
    fun refresh() {
        if (rows !is Load.Ready) return
        scope.launch {
            val now = loaded(io) { core.seerrDiscover() }
            if (now is Load.Ready || (now is Load.Failed && now.signedOut)) rows = now
        }
        scope.launch {
            val now = loaded(io) { core.seerrRequests() }
            if (now is Load.Ready || mine !is Load.Ready) mine = now
        }
    }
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

    fun load() {
        state = Load.Loading
        scope.launch { shown(loaded(io) { core.seerrTitle(kind, tmdb) }) }
    }

    private fun shown(page: Load<SeerrTitle>) {
        state = page
        if (page is Load.Ready) chosen = page.value.seasons.map { it.number }.toSet()
    }

    fun toggle(season: Int) {
        chosen = if (season in chosen) chosen - season else chosen + season
    }

    /** The button that sends the request, as the desktop's says it. */
    val button: String
        get() = when {
            asking -> "Requesting…"
            kind == SeerrKind.Movie -> "Request"
            chosen.isEmpty() -> "Choose a season"
            chosen.size == 1 -> "Request season ${chosen.first()}"
            else -> "Request ${chosen.size} seasons"
        }

    fun request() {
        val page = (state as? Load.Ready)?.value ?: return
        if (asking || !page.canRequest) return
        val seasons = if (kind == SeerrKind.Tv) chosen.sorted() else emptyList()
        if (kind == SeerrKind.Tv && seasons.isEmpty()) return
        asking = true
        error = null
        scope.launch {
            val done = loaded(io) { core.seerrRequest(kind, tmdb, seasons) }
            asking = false
            when {
                done is Load.Ready -> shown(done)
                done is Load.Failed && done.signedOut -> state = done
                done is Load.Failed -> error = done.why
            }
        }
    }
}
