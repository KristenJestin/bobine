package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.EpisodeRow
import org.bobine.core.LibraryKind
import org.bobine.core.Version
import org.bobine.core.SeriesPage

@Composable
internal fun SeriesScreen(model: SeriesModel, list: LazyListState, open: (Page) -> Unit, back: () -> Unit) {
    AnimatedContent(model.state, contentKey = { it.javaClass }, label = "series", modifier = Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> Column { Bar("", back); LoadingGrid() }
            is Load.Failed -> Column { Bar("", back); Failure(state) { model.load() } }
            is Load.Ready -> SeriesBody(state.value, model, list, open, back)
        }
    }
}

private fun years(series: SeriesPage): String? = when {
    series.year == null -> null
    series.endYear != null && series.endYear != series.year -> "${series.year}–${series.endYear}"
    else -> "${series.year}"
}

/** `S2 · E1`. */
internal fun EpisodeRow.place(): String = listOfNotNull(seasonNumber?.let { "S$it" }, number?.let { "E$it" }).joinToString(" · ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesBody(series: SeriesPage, model: SeriesModel, list: LazyListState, open: (Page) -> Unit, back: () -> Unit) {
    val seen = remember { mutableSetOf<Any>() }
    val play = LocalPlay.current
    val marks = LocalMarks.current
    // The sheet's actions outlive it: a download it queues is not cancelled as it closes.
    val scope = rememberCoroutineScope()
    // An episode in several versions asks which one plays, as the film page's pills do.
    var choosing by remember { mutableStateOf<EpisodeRow?>(null) }
    val start: (EpisodeRow) -> Unit = { episode ->
        if (episode.versions.size > 1) {
            choosing = episode
        } else {
            play(PlayRequest(episode.id))
        }
    }
    choosing?.let { episode ->
        VersionChoice(episode, onChoose = { version -> choosing = null; play(PlayRequest(episode.id, version.id)) }, onDismiss = { choosing = null })
    }
    // A long press on an episode: its actions.
    var acting by remember { mutableStateOf<EpisodeRow?>(null) }
    var adding by remember { mutableStateOf<EpisodeRow?>(null) }
    val playlists = LocalPlaylists.current
    acting?.let { episode ->
        EpisodeSheet(
            episode,
            marks,
            scope,
            onPlay = { start(episode) },
            onAddToPlaylist = playlists?.let { { adding = episode } },
            onDismiss = { acting = null },
        )
    }
    adding?.let { episode ->
        AddToPlaylistSheet(listOf(series.title, episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), episode.id, series = false) {
            adding = null
        }
    }
    // Opened for the episode to watch: the page goes to it once, the item above it at the top,
    // unless it is already in view or the viewer scrolled first. Never again: not after a refresh.
    model.landing?.let { aim ->
        LaunchedEffect(aim) {
            try {
                // The episodes just came: their first layout.
                withFrameNanos {}
                val at = (model.episodes as? Load.Ready)?.value?.indexOfFirst { it.id == aim } ?: -1
                val untouched = !list.isScrollInProgress && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
                val layout = list.layoutInfo
                val inView = layout.visibleItemsInfo.any { it.key == aim && it.offset + it.size <= layout.viewportEndOffset }
                if (at >= 0 && untouched && !inView) list.animateScrollToItem(SEASONS_ITEM + at)
            } finally {
                model.landed()
            }
        }
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().statusBarShade { list.canScrollBackward }.testTag("series"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(series.backdrop, series.poster, series.title, listOfNotNull(years(series), series.ageRating).joinToString(" · "), series.rating, back)
                if (series.genres.isNotEmpty()) Genres(series.genres, LibraryKind.Series, open)
                series.overview?.let { Paragraph(it) }
                // The episode to watch, else the first again once every one is watched: the main
                // action, filled, first in the line as on the film's page and the desktop.
                val main = series.next ?: series.again
                if (main != null || marks != null || series.trailer != null) {
                    FlowRow(
                        Modifier.padding(horizontal = 16.dp).testTag("series-actions"),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val centred = Modifier.align(Alignment.CenterVertically)
                        main?.let { episode ->
                            PlayButton(seriesPlayLabel(episode), centred.testTag("play"), detail = episode.title.ifEmpty { null }) {
                                start(episode)
                            }
                        }
                        if (marks != null) {
                            val inList = marks.shown(series.id, Mark.MyList, series.favourite)
                            IconAction("My list", if (inList) Icons.Check else Icons.Plus, inList, "my-list", centred) {
                                marks.toggleListed(series.id, series.favourite)
                            }
                        }
                        series.trailer?.let { TrailerAction(series.id, it, centred) }
                    }
                }
            }
        }
        // At SEASONS_ITEM, the episodes right after it.
        item(key = "seasons") {
            // What Download said of the season shown, under the line.
            var said by remember(model.season) { mutableStateOf<String?>(null) }
            val seasons: @Composable (Modifier) -> Unit = { modifier ->
                LazyRow(modifier, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(series.seasons, key = { it.id }) { season ->
                        Pill(season.name, selected = season.id == model.season) { model.choose(season.id) }
                    }
                }
            }
            val actions: @Composable () -> Unit = {
                model.season?.let { season ->
                    if (marks != null) SeasonWatched(season, model.episodes, marks)
                    DownloadSeason(series.id, season) { said = it }
                }
            }
            BoxWithConstraints {
                // The season's actions, icons with short names, at the right of its pills; under
                // them when the line is short for the font (a narrow phone, a large font), so the
                // pills keep their room.
                val beside = maxWidth / LocalDensity.current.fontScale >= ROOM_BESIDE
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (beside) {
                        Row(Modifier.padding(end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            seasons(Modifier.weight(1f))
                            actions()
                        }
                    } else {
                        seasons(Modifier)
                        Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) { actions() }
                    }
                    AnimatedVisibility(said != null, enter = fadeIn(), exit = fadeOut()) {
                        Text(said.orEmpty(), color = Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
        when (val episodes = model.episodes) {
            Load.Loading -> item(key = "loading") { LoadingGrid() }
            is Load.Failed -> item(key = "failed") { Failure(episodes) { model.season?.let { model.choose(it) } } }
            is Load.Ready -> {
                if (episodes.value.isEmpty()) item(key = "none") { Quiet("No episode in this season.") }
                itemsIndexed(episodes.value, key = { _, row -> row.id }) { at, episode ->
                    Appearing(episode.id, at, seen, Modifier.animateItem()) {
                        val watched = marks?.shown(episode.id, Mark.Watched, episode.watched) ?: episode.watched
                        Episode(episode, next = episode.id == series.next?.id, watched = watched, progress = marks.progress(episode), onLongPress = { acting = episode }) { start(episode) }
                    }
                }
            }
        }
        if (series.cast.isNotEmpty()) item(key = "cast") { Section("Cast") { Cast(series.cast, open) } }
    }
}

/** Which version of [episode] plays: the film page's pills, one per version. */
@Composable
private fun VersionChoice(episode: EpisodeRow, onChoose: (Version) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which version?") },
        text = {
            // Landscape leaves the dialog little height: four versions or more scroll.
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("episode-versions"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(listOf(episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), color = Muted, fontSize = 13.sp)
                episode.versions.forEach { version ->
                    Pill(version.name, selected = false, Modifier.testTag("episode-version")) { onChoose(version) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Cream) } },
        containerColor = Raised,
        titleContentColor = Cream,
        textContentColor = Muted,
    )
}

/**
 * Watched, for the season: on when each of its episodes shown is; a press marks them all as
 * watched, or as unwatched when on. Faint, and doing nothing, until the episodes are there.
 */
@Composable
private fun SeasonWatched(season: String, episodes: Load<List<EpisodeRow>>, marks: Marks) {
    val shown = (episodes as? Load.Ready)?.value.orEmpty()
    val all = shown.isNotEmpty() && marks.allWatched(shown)
    IconAction("Watched", if (all) Icons.Check else Icons.CheckRing, all, "season-watched", Modifier.alpha(if (shown.isEmpty()) 0.4f else 1f)) {
        if (shown.isNotEmpty()) marks.toggleSeason(season, shown)
    }
}

/** An episode's actions: Play, Mark as watched or unwatched, Download when it may be, Add to a playlist. */
@Composable
private fun EpisodeSheet(
    episode: EpisodeRow,
    marks: Marks?,
    scope: CoroutineScope,
    onPlay: () -> Unit,
    onAddToPlaylist: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val downloads = LocalDownloads.current
    val context = LocalContext.current
    val actions = buildList {
        add(Action("Play", Icons.Play, "action-play", onPlay))
        if (marks != null) {
            val watched = marks.shown(episode.id, Mark.Watched, episode.watched)
            add(
                Action(if (watched) "Mark as unwatched" else "Mark as watched", if (watched) Icons.CheckRing else Icons.Check, "action-watched") {
                    marks.toggleWatched(episode.id, episode.watched)
                },
            )
        }
        if (downloads != null && episode.downloadable) {
            add(
                Action("Download", Icons.Download, "action-download") {
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { downloads.downloadEpisode(episode.id, null) } }
                            .onSuccess { Downloading.start(context) }
                    }
                },
            )
        }
        onAddToPlaylist?.let { add(Action("Add to a playlist", Icons.Playlist, "action-playlist", it)) }
    }
    ActionSheet(listOf(episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), null, actions, onDismiss)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Episode(episode: EpisodeRow, next: Boolean, watched: Boolean, progress: Float?, onLongPress: () -> Unit, onPlay: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(onLongClick = onLongPress, onClick = onPlay).padding(horizontal = 16.dp).testTag("episode"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(STILL_WIDTH).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).border(1.dp, if (next) Cream else Line, RoundedCornerShape(8.dp))) {
            ServerImage(episode.still, Images.STILL, Modifier.fillMaxSize())
            progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOfNotNull(episode.number?.let { "$it." }, episode.title).joinToString(" "),
                color = Cream,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                episode.minutes?.let { Text("${it}m", color = Muted, fontSize = 12.sp) }
                if (next) Text("Next", color = Cream, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                if (watched) Icon(Icons.Check, contentDescription = "Watched", tint = Muted, modifier = Modifier.size(14.dp))
            }
            episode.overview?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (episode.downloadable) DownloadButton(Downloadable(episode.id, episode = true))
        }
    }
}

private val STILL_WIDTH: Dp = 132.dp

/** The index of the seasons' line in a series' page: the header comes first, the episodes after it. */
private const val SEASONS_ITEM = 1

/** The width, at the phone's own font size, under which the season's actions go under its pills. */
private val ROOM_BESIDE: Dp = 240.dp
