package org.bobine.app

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage

/** A part of the Downloads page: the films, then each season of each series. */
data class Section(val title: String, val rows: List<DownloadRow>)

/** The films first, then each series in the order its first download was queued, by season and episode. */
fun sections(rows: List<DownloadRow>): List<Section> {
    val films = rows.filter { it.series == null }
    val episodes = rows.filter { it.series != null }
    val bySeries = episodes.groupBy { it.series }.values.flatMap { series ->
        series.groupBy { it.season }.toSortedMap(nullsLast<Int>()).map { (season, inSeason) ->
            val name = series.first().seriesTitle.orEmpty()
            Section(
                if (season == null) name else "$name · Season $season",
                inSeason.sortedWith(compareBy(nullsLast<Int>()) { it.episode }),
            )
        }
    }
    return listOfNotNull(Section("Films", films).takeIf { films.isNotEmpty() }) + bySeries
}

/** A size as the page says it: `4.2 GB`, `730 MB`. Decimal units, as the core's refusals. */
fun size(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> String.format(Locale.ROOT, "%.1f GB", bytes / 1e9)
    else -> String.format(Locale.ROOT, "%d MB", bytes / 1_000_000)
}

/** What a row says of its state. */
fun said(row: DownloadRow): String = when (val state = row.state) {
    DownloadState.Queued -> "Queued"
    DownloadState.Downloading -> "${(row.progress * 100).toInt()}% · ${size(row.received)} of ${row.size?.let(::size) ?: "?"}"
    is DownloadState.Paused -> "${state.why} · ${(row.progress * 100).toInt()}%"
    DownloadState.Done -> listOfNotNull(
        row.size?.let(::size),
        "Watched".takeIf { row.watched },
        "No longer on the server".takeIf { row.gone },
        "Update available".takeIf { row.update },
    ).joinToString(" · ")
    is DownloadState.Failed -> state.why
}

/**
 * The Downloads page's state: the page as the core last said it, refreshed while it shows, and
 * what Pause, Resume and Remove do. [startWorker] runs the queue (WorkManager) once a download is
 * resumed. Calls go to [io].
 */
class DownloadsModel(
    private val downloads: Downloads,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val startWorker: () -> Unit,
) {
    var page by mutableStateOf<DownloadsPage?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    suspend fun refresh() {
        runCatching { withContext(io) { downloads.page() } }
            .onSuccess { page = it }
            .onFailure { error = it.message }
    }

    fun pause(id: String) = act { downloads.pause(id) }

    fun resume(id: String) = act {
        downloads.resume(id)
        startWorker()
    }

    fun remove(id: String) = act { downloads.remove(id) }

    /** The download whose removal waits for a yes: a 20 GB file is not deleted at one tap. */
    var removing by mutableStateOf<DownloadRow?>(null)
        private set

    fun askRemove(row: DownloadRow) {
        remove(row.id)
    }

    fun keep() {
        removing = null
    }

    fun confirmRemove() {
        val row = removing ?: return
        removing = null
        remove(row.id)
    }

    private fun act(call: () -> Unit) {
        scope.launch {
            error = null
            runCatching { withContext(io) { call() } }.onFailure { error = it.message }
            refresh()
        }
    }
}

/**
 * Every download with its progress, Pause or Resume, and Remove; the space used and free at the
 * top. [offline]: the server cannot be reached, the page says so and offers [onRetry].
 */
@Composable
fun DownloadsScreen(
    model: DownloadsModel,
    offline: Boolean,
    onBack: (() -> Unit)?,
    onRetry: (() -> Unit)?,
) {
    LaunchedEffect(model) {
        while (true) {
            model.refresh()
            delay(700)
        }
    }
    val page = model.page
    model.removing?.let { row ->
        AlertDialog(
            onDismissRequest = model::keep,
            title = { Text("Remove ${row.title}?") },
            text = { Text("Its file is deleted from the phone. It can be downloaded again from its page.") },
            confirmButton = {
                TextButton(onClick = model::confirmRemove, modifier = Modifier.testTag("remove-confirm")) { Text("Remove", color = Danger) }
            },
            dismissButton = { TextButton(onClick = model::keep) { Text("Keep", color = Cream) } },
            containerColor = Raised,
            titleContentColor = Cream,
            textContentColor = Muted,
        )
    }
    Column(Modifier.fillMaxSize().background(Ink).safeDrawingPadding().padding(horizontal = 24.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                TextButton(onClick = onBack, modifier = Modifier.testTag("back")) { Text("‹ Back", color = Muted) }
                Spacer(Modifier.width(8.dp))
            }
            Text("Downloads", color = Cream, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(12.dp))
            AnimatedVisibility(offline, enter = fadeIn(), exit = fadeOut()) {
                Text(
                    "Offline",
                    color = Cream,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .testTag("offline")
                        .border(1.dp, Line, RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (page != null) {
                Text("${size(page.used)} used · ${size(page.free)} free", color = Muted, fontSize = 13.sp, modifier = Modifier.testTag("space"))
            }
            if (offline && onRetry != null) {
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = onRetry) { Text("Try again", color = Cream) }
            }
        }
        model.error?.let { Text(it, color = Danger, fontSize = 13.sp) }
        Crossfade(page?.rows?.isEmpty(), label = "downloads") { empty ->
            when (empty) {
                null -> Box(Modifier.fillMaxSize())
                true -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (offline) "Nothing downloaded: what needs the server comes back with the network." else "Nothing downloaded yet.",
                        color = Muted,
                        fontSize = 15.sp,
                    )
                }
                false -> LazyColumn(Modifier.fillMaxSize().testTag("downloads")) {
                    sections(page?.rows.orEmpty()).forEach { section ->
                        item(key = "section:${section.title}") {
                            Text(
                                section.title,
                                color = Muted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.animateItem().padding(top = 16.dp, bottom = 6.dp),
                            )
                        }
                        items(section.rows, key = { it.id }) { row ->
                            DownloadLine(row, model, Modifier.animateItem())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadLine(row: DownloadRow, model: DownloadsModel, modifier: Modifier) {
    val progress by animateFloatAsState(row.progress, label = "progress")
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("download:${row.id}"), verticalAlignment = Alignment.CenterVertically) {
        Poster(row.poster, Modifier.size(width = 48.dp, height = 72.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, color = Cream, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            row.caption?.let { Text(it, color = Muted, fontSize = 12.sp) }
            Crossfade(said(row), label = "state") { Text(it, color = Muted, fontSize = 12.sp) }
            AnimatedVisibility(row.state != DownloadState.Done, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp),
                    color = Cream,
                    trackColor = Line,
                    drawStopIndicator = {},
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        when (row.state) {
            DownloadState.Queued, DownloadState.Downloading ->
                TextButton(onClick = { model.pause(row.id) }, modifier = Modifier.testTag("pause:${row.id}")) { Text("Pause", color = Cream) }
            is DownloadState.Paused, is DownloadState.Failed ->
                TextButton(onClick = { model.resume(row.id) }, modifier = Modifier.testTag("resume:${row.id}")) { Text("Resume", color = Cream) }
            DownloadState.Done -> Unit
        }
        TextButton(onClick = { model.askRemove(row) }, modifier = Modifier.testTag("remove:${row.id}")) { Text("Remove", color = Muted) }
    }
}

/** A poster kept with a download, read from its file: no server needed. */
@Composable
private fun Poster(path: String?, modifier: Modifier) {
    var bitmap by remember(path) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = path?.let { withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() } }
    }
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Raised)) {
        Crossfade(bitmap, label = "poster") { now ->
            if (now != null) {
                Image(now.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
