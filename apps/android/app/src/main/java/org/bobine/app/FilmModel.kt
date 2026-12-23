package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.bobine.core.BobineCore
import org.bobine.core.CollectionRow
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
) {
    var state by mutableStateOf<Load<FilmPage>>(Load.Loading)
        private set
    var version by mutableStateOf(0)

    /** The collection the film belongs to, with its other films; null while unknown, or in none. */
    var collection by mutableStateOf<CollectionRow?>(null)
        private set

    fun load() {
        state = Load.Loading
        scope.launch { state = asked() }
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
        return loaded(io) { core.film(id) }.also { if (it is Load.Ready) marks?.heard(at, listOf(id)) }
    }
}

/**
 * The tracks' line of a film's page (#283): `AAC 5.1 · 6 subtitles`, the chosen version's name
 * first when there are [several].
 */
internal fun tracksLine(version: Version, several: Boolean): String {
    val audio = when (version.audio.size) {
        0 -> null
        1 -> trackSides(version.audio.first()).let { (language, format) -> format.ifEmpty { language } }
        else -> "${version.audio.size} audio tracks"
    }
    val subtitles = when (version.subtitles.size) {
        0 -> "No subtitles"
        1 -> "1 subtitle"
        else -> "${version.subtitles.size} subtitles"
    }
    return listOfNotNull(version.name.takeIf { several }, audio, subtitles).joinToString(" · ")
}

/**
 * A track's language, left in the sheet, and its format, right: `English` and `TrueHD 7.1`. The
 * core names a track language first (`labels.rs`); one it names otherwise is said whole, left.
 */
internal fun trackSides(label: String): Pair<String, String> =
    if (" · " in label) label.substringBefore(" · ") to label.substringAfter(" · ") else label to ""

/** The facts under a film's title: `2014 · 2h 21m · PG-13 · 4K`, the version named when it is the only one. */
internal fun filmFacts(year: Int?, minutes: Int?, ageRating: String?, versions: List<Version>): String =
    listOfNotNull(facts(year, minutes, ageRating).ifEmpty { null }, versions.singleOrNull()?.name).joinToString(" · ")

/** What is left of a started title: `1h 12m left`, `18m left`. */
internal fun timeLeft(minutes: Int?, progress: Float?): String? {
    if (minutes == null || progress == null) return null
    val left = (minutes * (1f - progress.coerceIn(0f, 1f))).roundToInt().coerceAtLeast(1)
    return if (left >= 60) "${left / 60}h ${left % 60}m left" else "${left}m left"
}
