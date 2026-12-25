package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.CollectionRow
import org.bobine.core.Downloads
import org.bobine.core.FilmPage
import org.bobine.core.Version

/**
 * A film's page, the version whose tracks it shows, and the collection it belongs to (#240): asked
 * beside the page, never before it, and left out when it cannot be had.
 */
class FilmModel(
    private val core: BobineCore,
    val id: String,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    /** The marks the page shows over what the server said ([Marks.heard]). */
    private val marks: Marks? = null,
    /** The phone's downloads: the page opens on the version on the phone (#295). */
    private val downloads: Downloads? = null,
) {
    var state by mutableStateOf<Load<FilmPage>>(Load.Loading)
        private set
    var version by mutableStateOf(0)

    /** The version whose file is whole on the phone; null when none is. */
    var downloaded by mutableStateOf<String?>(null)
        private set

    /**
     * Whether the watchlist holds the film (#338), asked with the page: its button shows once both
     * answered, so that the line of actions never moves; null with no watchlist chosen, or when it
     * cannot be had.
     */
    var inWatchlist by mutableStateOf<Boolean?>(null)
        private set

    /** The collection the film belongs to, with its other films; null while unknown, or in none. */
    var collection by mutableStateOf<CollectionRow?>(null)
        private set

    fun load() {
        state = Load.Loading
        scope.launch {
            // Read beside the server's page, so that the page opens on the version on the phone
            // instead of turning to it once shown; read once, so that a download ending later
            // leaves the version the viewer chose alone.
            val (page, kept) = coroutineScope {
                val kept = async { downloads?.onPhone(id, io)?.version }
                asked() to kept.await()
            }
            if (page is Load.Ready) {
                page.value.versions.indexOfFirst { it.id == kept }.takeIf { it >= 0 }?.let { version = it }
                downloaded = kept
            }
            state = page
        }
        if (collection == null) {
            scope.launch {
                val at = marks?.stamp() ?: 0L
                (loaded(io) { core.collectionOf(id) } as? Load.Ready)?.value?.let { row ->
                    marks?.heardCards(at, row.films)
                    collection = row
                }
            }
        }
    }

    /** Asked again, back from the player: the page stays as it is until the server answers. */
    fun refresh() {
        scope.launch { (asked() as? Load.Ready)?.let { state = it } }
    }

    private suspend fun asked(): Load<FilmPage> {
        val at = marks?.stamp() ?: 0L
        scope.askInWatchlist(core, id, io, inWatchlist) { inWatchlist = it }
        return loaded(io) { core.film(id) }.also {
            // Its similar titles' posters too, as a row of the Home's.
            if (it is Load.Ready) marks?.heard(at, listOf(id) + it.value.similar.map { card -> card.key })
        }
    }
}

/**
 * The tracks' line of a film's page (#283): `AAC 5.1 · 6 subtitles`, the chosen version's name
 * first when there are [several].
 */
internal fun tracksLine(version: Version, several: Boolean): String {
    val audio = when (version.audio.size) {
        0 -> null
        1 -> version.audio.first().let { it.format.ifEmpty { it.language } }
        else -> "${version.audio.size} audio tracks"
    }
    val subtitles = when (version.subtitles.size) {
        0 -> "No subtitles"
        1 -> "1 subtitle"
        else -> "${version.subtitles.size} subtitles"
    }
    return listOfNotNull(version.name.takeIf { several }, audio, subtitles).joinToString(" · ")
}

/** What the versions' sheet says beside [version]: `On this phone` when it is the one [downloaded]. */
internal fun versionNote(version: Version, downloaded: String?): String? = "On this phone".takeIf { version.id == downloaded }

/** The facts under a film's title: `2014 · 2h 21m · PG-13 · 4K`, the version named when it is the only one. */
internal fun filmFacts(year: Int?, minutes: Int?, ageRating: String?, versions: List<Version>): String =
    listOfNotNull(facts(year, minutes, ageRating).ifEmpty { null }, versions.singleOrNull()?.name).joinToString(" · ")

/** What is left of a started title: `1h 12m left`, `18m left`. */
internal fun timeLeft(minutes: Int?, progress: Float?): String? {
    if (minutes == null || progress == null) return null
    // A minute begun counts whole, as the core's `time_left` says it on the Home (#284); the
    // thousandth spares a float's dust a minute of its own.
    val left = ceil(minutes * (1f - progress.coerceIn(0f, 1f)) - 0.001f).toInt().coerceAtLeast(1)
    return when {
        left < 60 -> "${left}m left"
        left % 60 == 0 -> "${left / 60}h left"
        else -> "${left / 60}h ${left % 60}m left"
    }
}
