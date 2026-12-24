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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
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

/**
 * Counts the changes made to several downloads at once (a season removed, episodes queued): each
 * title's mark reads its download again at once rather than at its next turn, so a page never
 * says a season removed while its episodes still wear the check.
 */
internal object DownloadsChanged {
    var count by mutableIntStateOf(0)
        private set

    fun bump() {
        Snapshot.withMutableSnapshot { count++ }
    }
}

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
        choosing = false
        scope.launch {
            refusal = null
            runCatching { withContext(io) { downloads.resume(title.id) } }
                .onSuccess { startWorker() }
                .onFailure { refusal = it.message ?: "The download could not resume." }
            refresh()
        }
    }

    /**
     * Removes the download, or stops it on its way, its part deleted: the button says Download at
     * once. Refused while [playing] is this title; a refusal says why and leaves it as it was.
     */
    fun remove(playing: String?) {
        choosing = false
        if (playing == title.id) {
            refusal = PLAYING_REFUSAL
            return
        }
        scope.launch {
            refusal = null
            runCatching { withContext(io) { downloads.remove(title.id) } }
                .onSuccess { row = null }
                .onFailure { refusal = it.message ?: "The download could not be removed." }
            refresh()
        }
    }

    /** What a tap does once the title has a download: the sheet of what is on the phone (#298). */
    fun tap() {
        if (row != null) choosing = true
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
    // Started again, so read at once, when several downloads changed together.
    LaunchedEffect(model, DownloadsChanged.count) {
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
    DownloadChoices(model)
}

/**
 * The sheet a press on a title's download opens (#298): what is on the phone (its version, its
 * size, or how far it came), then Remove, Cancel, or Resume.
 */
@Composable
private fun DownloadChoices(model: DownloadButtonModel) {
    val row = model.row
    if (!model.choosing || row == null) return
    val playing = LocalPlaying.current
    val heading = when (row.state) {
        DownloadState.Done -> "On this phone"
        DownloadState.Queued, DownloadState.Downloading -> "Downloading"
        is DownloadState.Paused -> "Paused"
        is DownloadState.Failed -> "Download failed"
    }
    Sheet(heading, null, "download-choices", onDismiss = model::dismiss) {
        val (version, weight) = onPhone(row)
        SheetLine(version, if (row.state == DownloadState.Done) weight else said(row), "download-on-phone")
        downloadChoices(row).forEach { (label, choice) ->
            SheetLine(label, null, choice.tag) {
                when (choice) {
                    DownloadChoice.GO_ON -> model.goOn()
                    DownloadChoice.CANCEL, DownloadChoice.REMOVE -> model.remove(playing)
                }
            }
        }
    }
}

/**
 * An episode's download mark, at its right (#283): the arrow, a ring that fills, the arrow in a
 * disc once on the phone; a thumb wide, its state said to the accessibility services. Why it was
 * refused or stopped is the episode's to show ([DownloadWhy]).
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
    DownloadChoices(model)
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
 * What the Download button shows before its word: the download icon, then the mark as the file
 * comes, its arc the progress and a hole lit at each third (#346); once on the phone the holes jump
 * once, then the arrow in a disc ([downloadMark]).
 */
@Composable
private fun DownloadMark(row: DownloadRow?, ink: Color = Cream) {
    val progress = animateFloatAsState(row?.progress ?: 0f, label = "download-progress")
    val state = row?.state
    val animations = StartLogo.animations()
    // Whether it was coming while shown: only then does its end jump.
    val seen = remember { Came() }
    var jumping by remember { mutableStateOf(false) }
    val done = state == DownloadState.Done
    LaunchedEffect(done) {
        if (!done) return@LaunchedEffect
        if (seen.coming && animations) {
            jumping = true
            delay((END_S * 1000).toLong())
        }
        seen.coming = false
        jumping = false
    }
    SideEffect { if (!done) seen.coming = state == DownloadState.Queued || state == DownloadState.Downloading }
    val ending = done && animations && (jumping || seen.coming)
    val moving = ending || downloadMoves(state, offline = false, animations)
    val seconds = reelSeconds(moving, ending)
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Crossfade(downloadShows(state, ending), label = "download-mark") { shows ->
            when (shows) {
                DownloadShows.ON_PHONE -> Icon(downloadMark(DownloadState.Done), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
                DownloadShows.MARK -> Reel(
                    {
                        val at = seconds.floatValue.takeIf { moving }
                        if (ending) endPose(at ?: END_S) else downloadPose(state ?: DownloadState.Queued, progress.value, at)
                    },
                    20.dp,
                    Modifier.testTag("download-mark"),
                )
                DownloadShows.ARROW -> Icon(Icons.Download, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Whether a download's mark was coming while shown. */
private class Came {
    var coming = false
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
                        DownloadsChanged.bump()
                        if (queued > 0) Downloading.start(context)
                        if (queued == 1) "1 episode queued." else "$queued episodes queued."
                    },
                    { it.message ?: "The download was refused." },
                ),
            )
        }
    }
    val onPhone = remember(series) { SeriesDownloadsModel(downloads, series, scope) }
    val playing = LocalPlaying.current
    LaunchedEffect(open) { if (open) onPhone.refresh() }
    IconAction("Download", Icons.Download, null, "download", modifier) { open = true }
    if (open) {
        Sheet("Download", null, "download-sheet", onDismiss = { open = false }) {
            SheetLine("Next $NEXT_EPISODES episodes", null, "download-next") { queue { downloads.downloadNext(series, NEXT_EPISODES) } }
            seasons.forEach { season ->
                SheetLine(season.name, seasonCount(season.episodes), "download-season") { queue { downloads.downloadSeason(series, season.id) } }
            }
            // What is on the phone, a season at a time (#298).
            if (onPhone.seasons.isNotEmpty()) SheetHeading("On this phone")
            onPhone.seasons.forEach { season ->
                SheetLine("Remove ${season.name}", season.said, "remove-season") {
                    open = false
                    onPhone.askRemove(season)
                }
            }
        }
    }
    if (onPhone.removing != null) {
        Question(
            onPhone.question,
            "Their files are deleted from the phone. They can be downloaded again from here.",
            listOf(Answer("Keep", run = onPhone::keep), Answer("Remove", "remove-season-confirm", removes = true) { onPhone.confirmRemove(playing, says) }),
            onDismiss = onPhone::keep,
        )
    }
}

/** What the sheet of a title's download offers (#298). */
enum class DownloadChoice(val tag: String) { GO_ON("download-go-on"), CANCEL("download-cancel"), REMOVE("download-remove") }

/** What a removal says while its title plays. */
const val PLAYING_REFUSAL = "This title is playing: close it to remove it."

/** What a download weighs on the phone: its file once whole, else what came of it. */
private fun onPhoneWeight(row: DownloadRow): Long = if (row.state == DownloadState.Done) row.size ?: row.received else row.received

/** What is on the phone of [row]: the version downloaded, and its size. */
fun onPhone(row: DownloadRow): Pair<String, String> = (row.versionName ?: "This version") to size(onPhoneWeight(row))

/** The lines of the sheet of [row]'s download, with their words. */
fun downloadChoices(row: DownloadRow): List<Pair<String, DownloadChoice>> {
    val remove = "Remove from this phone" to DownloadChoice.REMOVE
    return when (row.state) {
        DownloadState.Done -> listOf(remove)
        DownloadState.Queued, DownloadState.Downloading -> listOf("Cancel the download" to DownloadChoice.CANCEL)
        is DownloadState.Paused -> listOf("Resume" to DownloadChoice.GO_ON, remove)
        is DownloadState.Failed -> listOf("Try again" to DownloadChoice.GO_ON, remove)
    }
}

/** A season's downloads on the phone, as a series' Download sheet says them (#298). */
data class SeasonOnPhone(val name: String, val rows: List<DownloadRow>) {
    val weight: Long
        get() = rows.sumOf { onPhoneWeight(it) }

    /** `2 episodes · 2.8 GB`. */
    val said: String
        get() = "${episodes(rows.size)} · ${size(weight)}"
}

private fun episodes(count: Int) = if (count == 1) "1 episode" else "$count episodes"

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
        runCatching { withContext(io) { downloads.page() } }.onSuccess { page ->
            seasons = page.rows.filter { it.series == series }
                .groupBy { it.season }
                .toSortedMap(nullsLast<Int>())
                .map { (season, rows) -> SeasonOnPhone(season?.let { "Season $it" } ?: "Other episodes", rows) }
        }
    }

    fun askRemove(season: SeasonOnPhone) {
        removing = season
    }

    fun keep() {
        removing = null
    }

    /** `Remove 2 episodes of Season 2? They take 2.8 GB.` */
    val question: String
        get() = removing?.let { season ->
            val they = if (season.rows.size == 1) "It takes" else "They take"
            "Remove ${episodes(season.rows.size)} of ${season.name}? $they ${size(season.weight)}."
        }.orEmpty()

    /**
     * Removes each download of the season asked, at once; none while one of them is [playing]. A
     * removal refused stops there and [says] why; else it says how many went.
     */
    fun confirmRemove(playing: String?, says: (String) -> Unit) {
        val season = removing ?: return
        removing = null
        if (season.rows.any { it.id == playing }) {
            says("An episode of ${season.name} is playing: close it to remove the season.")
            return
        }
        scope.launch {
            val done = runCatching { withContext(io) { season.rows.forEach { downloads.remove(it.id) } } }
            DownloadsChanged.bump()
            says(done.fold({ "${episodes(season.rows.size)} removed." }, { it.message ?: "The downloads could not be removed." }))
            refresh()
        }
    }
}

/** How many episodes Download's first line queues. */
private const val NEXT_EPISODES = 3
