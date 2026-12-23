package org.bobine.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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

/** The downloads the pages' buttons queue into: none where the app has none (the tests' pages). */
val LocalDownloads = compositionLocalOf<Downloads?> { null }

/** Opens the Downloads page, from the Home's menu. */
val LocalOpenDownloads = compositionLocalOf<(() -> Unit)?> { null }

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
 * Download, beside Play on a film's or an episode's page: Download, then its progress, then
 * Downloaded. A refusal (not enough space) shows under it. The first tap asks to show the
 * downloads' notification; the downloads run whatever the answer. [stacked]: its mark in a ring
 * and its word under it, as the other actions of a film's page ([StackedAction]).
 */
@Composable
fun DownloadButton(title: Downloadable, modifier: Modifier = Modifier, stacked: Boolean = false) {
    val downloads = LocalDownloads.current ?: return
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
    Column(modifier, horizontalAlignment = if (stacked) Alignment.CenterHorizontally else Alignment.Start) {
        if (stacked) {
            StackedAction(Modifier.testTag("download"), Modifier.clickable(role = Role.Button, onClick = press), mark = { DownloadMark(model.row) }) {
                Crossfade(model.label, label = "download") { Text(it, color = Cream, fontSize = 12.sp, textAlign = TextAlign.Center) }
            }
        } else {
            OutlinedButton(
                onClick = press,
                modifier = Modifier.height(48.dp).testTag("download"),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                border = BorderStroke(1.dp, Line),
                contentPadding = PaddingValues(start = 16.dp, end = 20.dp),
            ) {
                DownloadMark(model.row)
                Spacer(Modifier.width(8.dp))
                Crossfade(model.label, label = "download") { Text(it, fontWeight = FontWeight.Medium) }
            }
        }
        AnimatedVisibility(model.refusal != null, enter = fadeIn(), exit = fadeOut()) {
            Text(model.refusal.orEmpty(), color = Danger, fontSize = 12.sp, modifier = Modifier.testTag("download-refused"))
        }
        AnimatedVisibility(model.refusal == null && model.why != null, enter = fadeIn(), exit = fadeOut()) {
            Text(model.why.orEmpty(), color = Muted, fontSize = 12.sp)
        }
    }
}

/**
 * What the Download button shows before its word: the download icon, then a ring that fills as the
 * file comes, then a check once it is on the phone.
 */
@Composable
private fun DownloadMark(row: DownloadRow?) {
    val progress by animateFloatAsState(row?.progress ?: 0f, label = "download-progress")
    Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
        Crossfade(row?.state?.let { it::class }, label = "download-mark") { state ->
            when (state) {
                DownloadState.Done::class -> Icon(Icons.Check, contentDescription = null, tint = Cream, modifier = Modifier.size(20.dp))
                DownloadState.Queued::class, DownloadState.Downloading::class -> CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(18.dp),
                    color = Cream,
                    trackColor = Line,
                    strokeWidth = 2.5.dp,
                    gapSize = 0.dp,
                )
                else -> Icon(Icons.Download, contentDescription = null, tint = Cream, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * Download season, beside a series' seasons: queues each of its episodes that can be downloaded,
 * when the phone has room for them all, and says how many, or why not.
 */
@Composable
fun DownloadSeason(series: String, season: String, modifier: Modifier = Modifier) {
    val downloads = LocalDownloads.current ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var said by remember(season) { mutableStateOf<String?>(null) }
    Column(modifier) {
        OutlinedButton(
            onClick = {
                scope.launch {
                    said = runCatching { withContext(Dispatchers.IO) { downloads.downloadSeason(series, season) } }.fold(
                        { queued ->
                            if (queued > 0) Downloading.start(context)
                            if (queued == 1) "1 episode queued." else "$queued episodes queued."
                        },
                        { it.message ?: "The download was refused." },
                    )
                }
            },
            modifier = Modifier.testTag("download-season"),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
        ) { Text("Download season") }
        AnimatedVisibility(said != null, enter = fadeIn(), exit = fadeOut()) {
            Text(said.orEmpty(), color = Muted, fontSize = 12.sp)
        }
    }
}
