package org.bobine.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.bobine.core.SeasonRow

/** The downloads the pages' buttons queue into: none where the app has none (the tests' pages). */
val LocalDownloads = compositionLocalOf<Downloads?> { null }

/**
 * The title playing now, if one is: its download is not removed under the viewer (#298). The
 * player opens over the pages, so it is the one [App] plays from the server.
 */
val LocalPlaying = compositionLocalOf<String?> { null }

/** What a Download button queues: a film or an episode, [version] or its first one. */
data class Downloadable(val id: String, val episode: Boolean = false, val version: String? = null)

/**
 * The state of a title's Download button: its download as the core says it, and the refusal of
 * the last try (no room, not allowed). [startWorker] runs the queue once the title is queued.
 */
class DownloadButtonModel(
    private val downloads: Downloads,
    private val title: Downloadable,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val startWorker: () -> Unit,
) {
    var row by mutableStateOf<DownloadRow?>(null)
        private set
    var refusal by mutableStateOf<String?>(null)
        private set

    /** Download, Queued, 42%, Resume (paused), Downloaded or Try again (failed). */
    val label: String
        get() = when (row?.state) {
            null -> "Download"
            DownloadState.Queued -> "Queued"
            DownloadState.Downloading -> "${((row?.progress ?: 0f) * 100).toInt()}%"
            is DownloadState.Paused -> "Resume"
            DownloadState.Done -> "Downloaded"
            is DownloadState.Failed -> "Try again"
        }

    /** Why it stopped, under the button: paused for lack of room, or what failed. */
    val why: String?
        get() = when (val state = row?.state) {
            is DownloadState.Paused -> state.why
            is DownloadState.Failed -> state.why
            else -> null
        }

    /** Whether the download is on its way: the button follows it. */
    val coming: Boolean
        get() = row?.state == DownloadState.Queued || row?.state == DownloadState.Downloading

    suspend fun refresh() {
        runCatching { withContext(io) { downloads.status(title.id) } }.onSuccess { row = it }
    }

    /** Whether the sheet of what is on the phone is open (#298). */
    var choosing by mutableStateOf(false)
        private set

    fun dismiss() {
        choosing = false
    }

    /** Resumes a paused or failed download. */
    fun goOn() {
    }

    /** Removes the download, or stops it on its way; refused while [playing] is this title. */
    fun remove(playing: String?) {
    }

    /** What a tap does once the title has a download: a paused or failed one goes on. */
    fun tap() {
        when (row?.state) {
            is DownloadState.Paused, is DownloadState.Failed -> scope.launch {
                refusal = null
                runCatching { withContext(io) { downloads.resume(title.id) } }
                    .onSuccess { startWorker() }
                    .onFailure { refusal = it.message ?: "The download could not resume." }
                refresh()
            }
            else -> Unit
        }
    }

    fun download() {
        scope.launch {
            refusal = null
            runCatching {
                withContext(io) {
                    if (title.episode) downloads.downloadEpisode(title.id, title.version) else downloads.downloadFilm(title.id, title.version)
                }
            }
                .onSuccess { startWorker() }
                .onFailure { refusal = it.message ?: "The download was refused." }
            refresh()
        }
    }
}

/**
 * A title's download as its page shows it: the [DownloadButtonModel], kept fresh, and what a press
 * does. The first press asks to show the downloads' notification; the downloads run whatever the
 * answer. Null where the app has no downloads.
 */
@Composable
internal fun rememberDownload(title: Downloadable): Pair<DownloadButtonModel, () -> Unit>? {
    val downloads = LocalDownloads.current ?: return null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = remember(title) { DownloadButtonModel(downloads, title, scope) { Downloading.start(context) } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.download() }
    LaunchedEffect(model) {
        while (true) {
            model.refresh()
            delay(if (model.coming) 1_000 else 5_000)
        }
    }
    val press = {
        when {
            model.row != null -> model.tap()
            Build.VERSION.SDK_INT >= 33 -> {
                NotificationQuestion.asked(context)
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            else -> model.download()
        }
    }
    return model to press
}

/**
 * Download, among a film's actions under Play: Download, then its progress, then Downloaded. A
 * refusal (not enough space) shows under it.
 */
@Composable
fun DownloadButton(title: Downloadable, modifier: Modifier = Modifier) {
    val (model, press) = rememberDownload(title) ?: return
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        StackedAction(Modifier.fillMaxWidth().testTag("download"), Modifier.clickable(role = Role.Button, onClick = press), mark = { DownloadMark(model.row) }) {
            Crossfade(model.label, label = "download") { ActionLabel(it) }
        }
        DownloadWhy(model)
    }
}

/**
 * An episode's download mark, at its right (#283): the arrow, a ring that fills, a check once on
 * the phone; a thumb wide, its state said to the accessibility services. Why it was refused or
 * stopped is the episode's to show ([DownloadWhy]).
 */
@Composable
internal fun EpisodeDownloadMark(model: DownloadButtonModel, press: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = press)
            .semantics { contentDescription = model.label }.testTag("episode-download"),
        contentAlignment = Alignment.Center,
    ) {
        DownloadMark(model.row, ink = if (model.row?.state == DownloadState.Done) Cream else Muted)
    }
}

/** Why a download was refused, or why it stopped (paused for lack of room, what failed). */
@Composable
internal fun DownloadWhy(model: DownloadButtonModel, modifier: Modifier = Modifier) {
    AnimatedVisibility(model.refusal != null, modifier, enter = fadeIn(), exit = fadeOut()) {
        Text(model.refusal.orEmpty(), color = Danger, fontSize = 12.sp, modifier = Modifier.testTag("download-refused"))
    }
    AnimatedVisibility(model.refusal == null && model.why != null, modifier, enter = fadeIn(), exit = fadeOut()) {
        Text(model.why.orEmpty(), color = Muted, fontSize = 12.sp)
    }
}

/**
 * What the Download button shows before its word: the download icon, then a ring that fills as the
 * file comes, then a check once it is on the phone.
 */
@Composable
private fun DownloadMark(row: DownloadRow?, ink: Color = Cream) {
    val progress by animateFloatAsState(row?.progress ?: 0f, label = "download-progress")
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Crossfade(row?.state?.let { it::class }, label = "download-mark") { state ->
            when (state) {
                DownloadState.Done::class -> Icon(Icons.Check, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                DownloadState.Queued::class, DownloadState.Downloading::class -> CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(18.dp),
                    color = Cream,
                    trackColor = Line,
                    strokeWidth = 2.5.dp,
                    gapSize = 0.dp,
                )
                else -> Icon(Icons.Download, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * Download, among a series' actions (#283): a sheet that queues the next 3 episodes not watched
 * and not on the phone (across seasons), or a season whole, each when the phone has room for them
 * all, and [says] how many, or why not.
 */
@Composable
fun DownloadSeries(series: String, seasons: List<SeasonRow>, modifier: Modifier = Modifier, says: (String) -> Unit) {
    val downloads = LocalDownloads.current ?: return
    val context = LocalContext.current
    // The sheet's choice outlives it: a download it queues is not cancelled as it closes.
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val queue: (() -> Int) -> Unit = { ask ->
        open = false
        scope.launch {
            says(
                runCatching { withContext(Dispatchers.IO) { ask() } }.fold(
                    { queued ->
                        if (queued > 0) Downloading.start(context)
                        if (queued == 1) "1 episode queued." else "$queued episodes queued."
                    },
                    { it.message ?: "The download was refused." },
                ),
            )
        }
    }
    IconAction("Download", Icons.Download, null, "download", modifier) { open = true }
    if (open) {
        Sheet("Download", null, "download-sheet", onDismiss = { open = false }) {
            SheetLine("Next $NEXT_EPISODES episodes", null, "download-next") { queue { downloads.downloadNext(series, NEXT_EPISODES) } }
            seasons.forEach { season ->
                SheetLine(season.name, seasonCount(season.episodes), "download-season") { queue { downloads.downloadSeason(series, season.id) } }
            }
        }
    }
}

/** What the sheet of a title's download offers (#298). */
enum class DownloadChoice(val tag: String) { GO_ON("download-go-on"), CANCEL("download-cancel"), REMOVE("download-remove") }

/** What a removal says while its title plays. */
const val PLAYING_REFUSAL = ""

/** What is on the phone of [row]: its version, and its size. */
fun onPhone(row: DownloadRow): Pair<String, String> = "" to ""

/** The lines of the sheet of [row]'s download, with their words. */
fun downloadChoices(row: DownloadRow): List<Pair<String, DownloadChoice>> = emptyList()

/** A season's downloads on the phone, as a series' Download sheet says them (#298). */
data class SeasonOnPhone(val name: String, val rows: List<DownloadRow>) {
    /** `2 episodes · 2.8 GB`. */
    val said: String
        get() = ""
}

/**
 * What a series' Download sheet says is on the phone, by season, and the removal of a season's
 * downloads, asked first. [says] is the page's line under its actions.
 */
class SeriesDownloadsModel(
    private val downloads: Downloads,
    private val series: String,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    var seasons by mutableStateOf<List<SeasonOnPhone>>(emptyList())
        private set
    var removing by mutableStateOf<SeasonOnPhone?>(null)
        private set

    suspend fun refresh() {
    }

    fun askRemove(season: SeasonOnPhone) {
    }

    fun keep() {
        removing = null
    }

    /** `Remove 2 episodes of Season 2?` */
    val question: String
        get() = ""

    fun confirmRemove(playing: String?, says: (String) -> Unit) {
    }
}

/** How many episodes Download's first line queues. */
private const val NEXT_EPISODES = 3
