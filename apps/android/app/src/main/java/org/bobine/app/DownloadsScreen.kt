package org.bobine.app

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import org.bobine.core.DownloadedTitle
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

/** What a finished download says when its file was deleted outside the app. */
const val FILE_MISSING = "File missing"

/** What a row says of its state; [offline]: the server cannot be reached. */
fun said(row: DownloadRow, offline: Boolean = false): String {
    val state = row.state
    val percent = (row.progress * 100).toInt()
    return when {
        // Nothing comes until the network is back: the row does not say it moves.
        offline && (state == DownloadState.Queued || state == DownloadState.Downloading) -> "Waiting for the network · $percent%"
        state == DownloadState.Queued -> "Queued"
        state == DownloadState.Downloading -> "$percent% · ${size(row.received)} of ${row.size?.let(::size) ?: "?"}"
        state is DownloadState.Paused -> "${state.why} · $percent%"
        // Finished, its file deleted outside the app: its Remove is on the row.
        state == DownloadState.Done && !row.playable -> FILE_MISSING
        state == DownloadState.Done -> listOfNotNull(
            "Ready",
            "Watched".takeIf { row.watched },
            "No longer on the server".takeIf { row.gone },
            "Update available".takeIf { row.update },
        ).joinToString(" · ")
        state is DownloadState.Failed -> state.why
        else -> ""
    }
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

    /** The days a watched download stays after its last play (#299): none with the switch off. */
    var removeAfter: Int? = null

    /** When each watched download goes by itself: its id to the days left. */
    var leaving by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    suspend fun refresh() {
        runCatching { withContext(io) { downloads.page() } }
            .onSuccess { page = it }
            .onFailure { error = it.message }
        val days = removeAfter
        leaving = if (days == null) emptyMap() else runCatching { withContext(io) { downloads.leaving(days) } }.getOrDefault(leaving)
    }

    fun pause(id: String) = act { downloads.pause(id) }

    fun resume(id: String) = act {
        downloads.resume(id)
        startWorker()
    }

    fun remove(id: String) = act { downloads.remove(id) }

    /** Brings the server's new file of a download marked as updated, the kept one playing meanwhile. */
    fun update(id: String) = act {
        downloads.startUpdate(id)
        startWorker()
    }

    /** The download whose removal waits for a yes: a 20 GB file is not deleted at one tap. */
    var removing by mutableStateOf<DownloadRow?>(null)
        private set

    fun askRemove(row: DownloadRow) {
        removing = row
    }

    fun keep() {
        removing = null
    }

    fun confirmRemove() {
        val row = removing ?: return
        removing = null
        if (opened?.id == row.id) opened = null
        remove(row.id)
    }

    /** The page of a download open over the list, from what was kept with it: no server. */
    var opened by mutableStateOf<DownloadedTitle?>(null)
        private set

    fun open(id: String) {
        scope.launch {
            error = null
            runCatching { withContext(io) { downloads.title(id) } }
                .onSuccess { opened = it }
                .onFailure { error = it.message }
        }
    }

    fun closeTitle() {
        opened = null
    }

    /** Asks to remove the download whose page is open. */
    fun askRemoveOpened() {
        val id = opened?.id ?: return
        page?.rows?.firstOrNull { it.id == id }?.let(::askRemove)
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
 * Every download: a bar with the round back arrow and the title, the space used and free on its
 * own line under it, then the films and each season of each series. A download ready to watch has
 * Play at hand; one still coming shows how far it is, with Pause or Resume. [offline]: the server
 * cannot be reached, the page says so and offers [onRetry]; [asking]: the start still waits for its
 * answer. A finished download plays from its file ([onPlay], by its id), and opens its page, from
 * what was kept.
 */
@Composable
fun DownloadsScreen(
    model: DownloadsModel,
    offline: Boolean,
    onBack: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onPlay: (String) -> Unit = {},
    /** The start still waits for the server: it may not be offline. */
    asking: Boolean = false,
    /** Where the list is scrolled, kept while another place shows (#238). */
    list: LazyListState = rememberLazyListState(),
) {
    model.removeAfter = WatchedRemoval.after(LocalContext.current)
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
    model.opened?.let { title ->
        BackHandler(onBack = model::closeTitle)
        DownloadedPage(title, onPlay = { onPlay(title.id) }, onRemove = model::askRemoveOpened, onBack = model::closeTitle)
        return
    }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = if (onBack == null) 16.dp else 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)
                .height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) BackButton(onBack)
            Text(
                "Downloads",
                color = Cream,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier.weight(1f).testTag("downloads-title"),
            )
            AnimatedVisibility(offline, enter = fadeIn(), exit = fadeOut()) {
                Box(Modifier.border(1.dp, Line, CircleShape).padding(horizontal = 12.dp, vertical = 5.dp)) {
                    Text(if (asking) "Connecting…" else "Offline", color = Cream, fontSize = 12.sp, modifier = Modifier.testTag("offline"))
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                page?.let { "${size(it.used)} used · ${size(it.free)} free" }.orEmpty(),
                color = Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).testTag("space"),
            )
            AnimatedVisibility(offline && onRetry != null, enter = fadeIn(), exit = fadeOut()) {
                OutlinedButton(
                    onClick = { onRetry?.invoke() },
                    modifier = Modifier.height(40.dp).testTag("retry"),
                    border = BorderStroke(1.dp, Line),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) { Text("Try again", fontSize = 13.sp, maxLines = 1) }
            }
        }
        if (page != null) model.error?.let { Text(it, color = Danger, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        Crossfade(page?.rows?.isEmpty(), label = "downloads") { empty ->
            when (empty) {
                null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    // No page: why, the storage missing.
                    model.error?.let { Text(it, color = Muted, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.testTag("downloads-error")) }
                }
                true -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Download, contentDescription = null, tint = Muted, modifier = Modifier.size(32.dp))
                        Text(
                            if (offline) "Nothing is downloaded on this phone. The server's films and series come back with the network." else "Films and episodes you download show here, to play without the network. Press Download on a film's or an episode's page.",
                            color = Muted,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                false -> LazyColumn(
                    Modifier.fillMaxSize().testTag("downloads"),
                    state = list,
                    contentPadding = PaddingValues(start = 16.dp, end = 8.dp, bottom = 24.dp),
                ) {
                    sections(page?.rows.orEmpty()).forEach { section ->
                        item(key = "section:${section.title}") {
                            Text(
                                section.title,
                                color = Cream,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.animateItem().padding(top = 16.dp, bottom = 4.dp),
                            )
                        }
                        items(section.rows, key = { it.id }) { row ->
                            DownloadLine(row, model, offline, onPlay, Modifier.animateItem())
                        }
                    }
                    item(key = "end") { Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) }
                }
            }
        }
    }
}

/** What a row says it holds: `2024 · 1080p · 1.4 GB`, or an episode's `S1 · E2 · 1080p · 730 MB`. */
fun holds(row: DownloadRow): String = listOfNotNull(row.caption, row.versionName, row.size?.let(::size)).joinToString(" · ")

/** A state the viewer has to act on: red, as everywhere in the app. */
private fun DownloadRow.stuck(): Boolean = when (val state = state) {
    is DownloadState.Failed -> true
    is DownloadState.Paused -> state.why != "Paused"
    DownloadState.Done -> !playable
    else -> false
}

@Composable
private fun DownloadLine(row: DownloadRow, model: DownloadsModel, offline: Boolean, onPlay: (String) -> Unit, modifier: Modifier) {
    val progress by animateFloatAsState(row.progress, label = "progress")
    val coming = row.state != DownloadState.Done
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = row.playable) { model.open(row.id) }
            .padding(vertical = 8.dp).testTag("download:${row.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 64.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Line, RoundedCornerShape(8.dp))) {
            Poster(row.poster, row.title, Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(row.title, color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            holds(row).takeIf { it.isNotEmpty() }?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            val ink by animateColorAsState(
                when {
                    row.stuck() -> Danger
                    row.playable -> Cream
                    else -> Muted
                },
                label = "state-ink",
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AnimatedVisibility(!coming && row.playable, enter = fadeIn(), exit = fadeOut()) {
                    Icon(downloadMark(DownloadState.Done), contentDescription = null, tint = Cream, modifier = Modifier.size(14.dp))
                }
                Crossfade(said(row, offline), label = "state") { Text(it, color = ink, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            model.leaving[row.id]?.let { days ->
                Text(removedIn(days), color = Muted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.testTag("leaving:${row.id}"))
            }
            AnimatedVisibility(coming, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp).clip(CircleShape),
                    color = Cream,
                    trackColor = Line,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }
        }
        Spacer(Modifier.width(4.dp))
        when (row.state) {
            DownloadState.Queued, DownloadState.Downloading ->
                IconButton(onClick = { model.pause(row.id) }, modifier = Modifier.testTag("pause:${row.id}")) {
                    Icon(Icons.Pause, contentDescription = "Pause", tint = Cream, modifier = Modifier.size(22.dp))
                }
            is DownloadState.Paused, is DownloadState.Failed ->
                IconButton(onClick = { model.resume(row.id) }, modifier = Modifier.testTag("resume:${row.id}")) {
                    Icon(Icons.Download, contentDescription = "Resume", tint = Cream, modifier = Modifier.size(22.dp))
                }
            DownloadState.Done -> if (row.update) {
                IconButton(onClick = { model.update(row.id) }, modifier = Modifier.testTag("update:${row.id}")) {
                    Icon(Icons.Update, contentDescription = "Update", tint = Cream, modifier = Modifier.size(22.dp))
                }
            }
        }
        // A whole file plays, also when an extra failed after it: Play at hand, the accent's ground.
        if (row.playable) {
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable { onPlay(row.id) }.testTag("play:${row.id}"),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(Cream), contentAlignment = Alignment.Center) {
                    Icon(Icons.Play, contentDescription = "Play", tint = Ink, modifier = Modifier.size(22.dp))
                }
            }
        }
        IconButton(onClick = { model.askRemove(row) }, modifier = Modifier.testTag("remove:${row.id}")) {
            Icon(Icons.Trash, contentDescription = "Remove", tint = Muted, modifier = Modifier.size(20.dp))
        }
    }
}

/** A poster kept with a download, read from its file: no server needed; the title's initial without one. */
@Composable
private fun Poster(path: String?, title: String, modifier: Modifier) {
    Box(modifier.background(Raised)) {
        if (path == null) Initial(title) else Kept(path, Modifier.fillMaxSize())
    }
}

/**
 * A downloaded title's page, from its download, as a film's page looks: its backdrop,
 * the round back arrow, Play first. What needs the server (cast, similar, lists) is not there.
 */
@Composable
private fun DownloadedPage(title: DownloadedTitle, onPlay: () -> Unit, onRemove: () -> Unit, onBack: () -> Unit) {
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxSize().background(Ink).statusBarShade { scroll.canScrollBackward }.verticalScroll(scroll)
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 24.dp).testTag("downloaded-title"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        TitleHeader(
            title.title,
            title.caption,
            rating = null,
            back = onBack,
            backdrop = { Kept(title.backdrop ?: title.poster, it) },
        )
        if (title.watched) Watched(Modifier.padding(horizontal = 16.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayButton("Play", Modifier.testTag("downloaded-play"), onClick = onPlay)
            OutlinedButton(
                onClick = onRemove,
                modifier = Modifier.height(48.dp).testTag("downloaded-remove"),
                border = BorderStroke(1.dp, Line),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                contentPadding = PaddingValues(start = 16.dp, end = 20.dp),
            ) {
                Icon(Icons.Trash, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Remove", fontWeight = FontWeight.Medium)
            }
        }
        title.overview?.let {
            Text(it, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }
    }
}

/** An image kept with a download, read from its file: no server needed. It fades in once read. */
@Composable
private fun Kept(path: String?, modifier: Modifier) {
    var bitmap by remember(path) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = path?.let { withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() } }
    }
    Box(modifier.background(Raised)) {
        Crossfade(bitmap, label = "kept") { now ->
            if (now != null) {
                Image(now.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
