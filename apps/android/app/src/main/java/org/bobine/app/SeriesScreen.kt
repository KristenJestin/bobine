package org.bobine.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.EpisodeRow
import org.bobine.core.LibraryKind
import org.bobine.core.SeriesPage
import org.bobine.core.Version

@Composable
internal fun SeriesScreen(model: SeriesModel, list: LazyListState, open: (Page) -> Unit, back: () -> Unit) {
    Arriving(model.state, Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> TitlePlaceholder(back)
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
    // A downloaded one plays its file, in the version kept: nothing to choose (#295).
    val downloads = LocalDownloads.current
    // Play from the start (#308) carries through the choice of a version.
    var fromStart by remember { mutableStateOf(false) }
    val start: (EpisodeRow, Boolean) -> Unit = { episode, again ->
        scope.launch {
            fromStart = again
            if (asksVersion(episode, downloads)) choosing = episode else play(PlayRequest(episode.id, fromStart = again))
        }
    }
    choosing?.let { episode ->
        VersionChoice(episode, onChoose = { version -> choosing = null; play(PlayRequest(episode.id, version.id, fromStart = fromStart)) }, onDismiss = { choosing = null })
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
            resumes = marks.progress(episode) != null,
            onPlay = { start(episode, it) },
            onAddToPlaylist = playlists?.let { { adding = episode } },
            onDismiss = { acting = null },
        )
    }
    adding?.let { episode ->
        AddToPlaylistSheet(listOf(series.title, episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), episode.id, series = false) {
            adding = null
        }
    }
    // The episodes to come take their place once nothing under them is on the screen with something
    // above them (#355): what the viewer scrolled to never moves.
    var upcoming by remember { mutableStateOf(model.upcoming) }
    LaunchedEffect(model.upcoming) {
        val answer = model.upcoming
        snapshotFlow { holdsUpcoming(list.layoutInfo.visibleItemsInfo.map { it.key }, list.canScrollBackward) }.first { !it }
        upcoming = answer
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().statusBarShade { list.canScrollBackward }.testTag("series"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val seasons = series.seasons.size.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" }
                Header(series.backdrop, series.poster, series.title, listOfNotNull(years(series), seasons, series.ageRating).joinToString(" · "), series.rating, back, logo = series.logo) {
                    if (series.genres.isNotEmpty()) Genres(series.genres, LibraryKind.Series, open)
                }
                // The episode to watch, else the first again once every one is watched: the page's
                // one large button, then Watchlist (#338), Favorite, Trailer and Download on one line (#283).
                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val main = series.next ?: series.again
                    main?.let { episode ->
                        PlayButton(seriesPlayLabel(episode), Modifier.fillMaxWidth().testTag("play"), detail = episode.title.ifEmpty { null }) {
                            start(episode, false)
                        }
                    }
                    // What Download said, under the line.
                    var said by remember { mutableStateOf<String?>(null) }
                    ActionLine(Modifier.fillMaxWidth().testTag("series-actions")) {
                        val column = Modifier.weight(1f)
                        if (marks != null) {
                            // Only while a watchlist is chosen (#338); a series watched whole goes in to be watched again.
                            model.inWatchlist?.let { listed -> WatchlistAction(series.id, listed, series.again != null, marks, column) }
                            val inList = marks.shown(series.id, Mark.MyList, series.favourite)
                            IconAction("Favorite", favoriteIcon(inList), inList, "my-list", column) {
                                marks.toggleListed(series.id, series.favourite)
                            }
                        }
                        series.trailer?.let { TrailerAction(series.id, it, column) }
                        if (LocalDownloads.current != null && series.seasons.isNotEmpty()) DownloadSeries(series.id, series.seasons, column) { said = it }
                    }
                    AnimatedVisibility(said != null, enter = fadeIn(), exit = fadeOut()) {
                        Text(said.orEmpty(), color = Muted, fontSize = 12.sp, modifier = Modifier.testTag("download-said"))
                    }
                    series.overview?.let { Overview(it) }
                }
            }
        }
        item(key = "seasons") {
            var choosingSeason by remember { mutableStateOf(false) }
            val shown = series.seasons.firstOrNull { it.id == model.season }
            if (choosingSeason) {
                Sheet("Seasons", null, "seasons-sheet", onDismiss = { choosingSeason = false }) {
                    series.seasons.forEach { season ->
                        SheetLine(season.name, null, "season", chosen = season.id == model.season) {
                            choosingSeason = false
                            model.choose(season.id)
                        }
                    }
                }
            }
            // The season shown, a pill that opens the list of seasons, and Mark all watched at its
            // right; under it when the line is short for the font.
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (shown != null) SeasonPill(shown.name, Modifier.align(Alignment.CenterVertically)) { choosingSeason = true }
                if (marks != null && model.season != null) SeasonWatched(model.season!!, model.episodes, marks, Modifier.align(Alignment.CenterVertically))
            }
        }
        when (val episodes = model.episodes) {
            // In the page's own list, never a list inside it (#333).
            Load.Loading -> item(key = "loading") { EpisodePlaceholders() }
            is Load.Failed -> item(key = "failed") { Failure(episodes) { model.season?.let { model.choose(it) } } }
            is Load.Ready -> {
                if (episodes.value.isEmpty()) item(key = "none") { Quiet("No episode in this season.") }
                val keys = keyedOnce(episodes.value.map { it.id })
                itemsIndexed(episodes.value, key = { at, _ -> keys[at] }) { at, episode ->
                    Appearing(keys[at], at, seen, Modifier.animateItem()) {
                        val watched = marks?.shown(episode.id, Mark.Watched, episode.watched) ?: episode.watched
                        Episode(
                            episode,
                            next = episode.id == series.next?.id,
                            watched = watched,
                            favourite = marks.favourite(episode),
                            progress = marks.progress(episode),
                            onLongPress = { acting = episode },
                        ) { start(episode, false) }
                    }
                }
            }
        }
        // Under the episodes once they are there, so that nothing above moves.
        if (model.episodes is Load.Ready) {
            val lines = upcomingLines(upcoming, series.seasons, model.season)
            if (lines.isNotEmpty()) item(key = "upcoming") { Upcoming(lines) }
        }
        if (series.cast.isNotEmpty()) item(key = UNDER_UPCOMING) { Section("Cast") { Cast(series.cast, open) } }
        // An item of its own, the last: composed only once it nears the screen, after a long season.
        if (series.similar.isNotEmpty()) item(key = SIMILAR) { SimilarTitles(series.similar, open) }
    }
}

/**
 * Which version of [episode] plays, in the app's sheet (#309): a line per version. It opens only
 * when none is on the phone, whose download plays in its own version (#295).
 */
@Composable
private fun VersionChoice(episode: EpisodeRow, onChoose: (Version) -> Unit, onDismiss: () -> Unit) {
    Sheet("Which version?", listOf(episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), "episode-versions", onDismiss) {
        episode.versions.forEach { version ->
            SheetLine(version.name, null, "episode-version") { onChoose(version) }
        }
    }
}

/**
 * A season's episodes to come (#355): a small heading, then a line each, its words dim at the left
 * and its day at the right; nothing to press. A screen reader hears one sentence a line.
 */
@Composable
private fun Upcoming(lines: List<UpcomingLine>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("upcoming"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Upcoming", color = Cream, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        lines.forEach { line ->
            Row(
                Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = line.said },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(line.words, color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                line.day?.let { Text(it, color = Cream, fontSize = 12.sp) }
            }
        }
    }
}

/** The season shown, one pill: a tap opens the list of seasons. */
@Composable
private fun SeasonPill(name: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = "Choose a season", onClick = onClick).testTag("season-pill"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.clip(CircleShape).background(Raised).border(1.dp, Line, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(name, color = Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Unfold, contentDescription = null, tint = Cream, modifier = Modifier.size(16.dp))
        }
    }
}

/**
 * Mark all watched, for the season: Mark all unwatched once each of its episodes shown is; on
 * or off as a switch. Faint, and doing nothing, until the episodes are there.
 */
@Composable
private fun SeasonWatched(season: String, episodes: Load<List<EpisodeRow>>, marks: Marks, modifier: Modifier = Modifier) {
    val shown = (episodes as? Load.Ready)?.value.orEmpty()
    val all = shown.isNotEmpty() && marks.allWatched(shown)
    Box(
        modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
            .toggleable(value = all, role = Role.Switch) { if (shown.isNotEmpty()) marks.toggleSeason(season, shown) }
            .alpha(if (shown.isEmpty()) 0.4f else 1f).padding(horizontal = 6.dp).testTag("season-watched"),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (all) "Mark all unwatched" else "Mark all watched", color = Muted, fontSize = 13.sp)
    }
}

/**
 * An episode's actions: Play, or Resume and Play from the start when [resumes]; Add to or Remove
 * from Favorites (#327), Mark as watched or unwatched, Download when it may be, Add to a playlist.
 */
@Composable
private fun EpisodeSheet(
    episode: EpisodeRow,
    marks: Marks?,
    scope: CoroutineScope,
    resumes: Boolean,
    onPlay: (fromStart: Boolean) -> Unit,
    onAddToPlaylist: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val downloads = LocalDownloads.current
    val context = LocalContext.current
    val actions = buildList {
        addAll(playActions(resumes, onPlay))
        if (marks != null) {
            val inList = marks.shown(episode.id, Mark.MyList, episode.favourite)
            add(
                Action(favoriteAction(inList), favoriteIcon(inList), "action-my-list") {
                    marks.toggleListed(episode.id, episode.favourite)
                },
            )
            val watched = marks.shown(episode.id, Mark.Watched, episode.watched)
            add(
                Action(if (watched) "Mark as unwatched" else "Mark as watched", watchedIcon(watched), "action-watched") {
                    marks.toggleWatched(episode.id, episode.watched)
                },
            )
        }
        if (downloads != null && episode.downloadable) {
            add(
                Action("Download", Icons.Download, "action-download") {
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { downloads.downloadEpisode(episode.id, null) } }
                            .onSuccess {
                                Downloading.start(context)
                                // Its line's mark reads its download at once, as after its arrow.
                                DownloadsChanged.bump()
                            }
                    }
                },
            )
        }
        onAddToPlaylist?.let { add(Action("Add to a playlist", Icons.Playlist, "action-playlist", it)) }
    }
    ActionSheet(listOf(episode.place(), episode.title).filter { it.isNotEmpty() }.joinToString(" · "), null, actions, onDismiss)
}

/**
 * An episode (#283): its still, a [favourite]'s heart on it (#327), its number and title, its length
 * or the time left, and at its right its download mark; its overview under them, on two lines; why
 * a download was refused under it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Episode(episode: EpisodeRow, next: Boolean, watched: Boolean, favourite: Boolean, progress: Float?, onLongPress: () -> Unit, onPlay: () -> Unit) {
    val download = if (episode.downloadable) rememberDownload(Downloadable(episode.id, episode = true)) else null
    Column(
        Modifier.fillMaxWidth().combinedClickable(onLongClick = onLongPress, onClick = onPlay).padding(horizontal = 16.dp).testTag("episode"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(STILL_WIDTH).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).border(1.dp, if (next) Cream else Line, RoundedCornerShape(8.dp))) {
                ServerImage(episode.still, Images.STILL, Modifier.fillMaxSize())
                progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
                // An episode is never in the watchlist: its series is (#358).
                PictureMarks(heart = favourite, bookmark = false, Modifier.align(Alignment.TopEnd))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    listOfNotNull(episode.number?.let { "$it." }, episode.title).joinToString(" "),
                    color = Cream,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val length = timeLeft(episode.minutes, progress) ?: episode.minutes?.let { "${it}m" }
                    length?.let { Text(it, color = Muted, fontSize = 12.sp) }
                    if (next) Text("Next", color = Cream, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    if (watched) Icon(Icons.Check, contentDescription = "Watched", tint = Muted, modifier = Modifier.size(14.dp))
                }
            }
            download?.let { (model, press) -> EpisodeDownloadMark(model, press) }
        }
        episode.overview?.let { Text(it, color = Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        download?.let { (model, _) -> DownloadWhy(model) }
    }
}

/**
 * A season's episodes on their way (#333): rows of an [Episode]'s shape, its still and two lines,
 * where the episodes come.
 */
@Composable
private fun EpisodePlaceholders() {
    Placeholders {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            repeat(4) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("placeholder-episode"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.width(STILL_WIDTH).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Raised))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.fillMaxWidth(0.8f).height(14.dp).clip(RoundedCornerShape(6.dp)).background(Raised))
                        Box(Modifier.fillMaxWidth(0.3f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(Raised))
                    }
                }
            }
        }
    }
}

private val STILL_WIDTH: Dp = 124.dp
