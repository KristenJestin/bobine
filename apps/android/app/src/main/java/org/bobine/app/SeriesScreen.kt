package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.EpisodeRow
import org.bobine.core.Version
import org.bobine.core.SeriesPage

@Composable
internal fun SeriesScreen(model: SeriesModel, list: LazyListState, back: () -> Unit) {
    AnimatedContent(model.state, contentKey = { it.javaClass }, label = "series", modifier = Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> Column { Bar("", back); LoadingGrid() }
            is Load.Failed -> Column { Bar("", back); Failure(state) { model.load() } }
            is Load.Ready -> SeriesBody(state.value, model, list, back)
        }
    }
}

private fun years(series: SeriesPage): String? = when {
    series.year == null -> null
    series.endYear != null && series.endYear != series.year -> "${series.year}–${series.endYear}"
    else -> "${series.year}"
}

/** `S2 · E1`. */
private fun EpisodeRow.place(): String = listOfNotNull(seasonNumber?.let { "S$it" }, number?.let { "E$it" }).joinToString(" · ")

@Composable
private fun SeriesBody(series: SeriesPage, model: SeriesModel, list: LazyListState, back: () -> Unit) {
    val seen = remember { mutableSetOf<Any>() }
    val play = LocalPlay.current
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
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().testTag("series"),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Header(series.backdrop, series.poster, series.title, listOfNotNull(years(series), series.ageRating).joinToString(" · "), series.rating, back)
                if (series.genres.isNotEmpty()) Text(series.genres.joinToString(", "), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
                series.overview?.let { Paragraph(it) }
            }
        }
        series.next?.let { next ->
            item(key = "next") {
                Column(
                    Modifier.fillMaxWidth().clickable { start(next) }.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(if (next.progress != null) "Continue" else "Up next", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("${next.place()} · ${next.title}", color = Cream, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("next"))
                }
            }
        }
        item(key = "seasons") {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(series.seasons, key = { it.id }) { season ->
                    Pill(season.name, selected = season.id == model.season) { model.choose(season.id) }
                }
            }
        }
        model.season?.let { season -> item(key = "download-season") { DownloadSeason(series.id, season, Modifier.padding(horizontal = 16.dp)) } }
        when (val episodes = model.episodes) {
            Load.Loading -> item(key = "loading") { LoadingGrid() }
            is Load.Failed -> item(key = "failed") { Failure(episodes) { model.season?.let { model.choose(it) } } }
            is Load.Ready -> {
                if (episodes.value.isEmpty()) item(key = "none") { Quiet("No episode in this season.") }
                itemsIndexed(episodes.value, key = { _, row -> row.id }) { at, episode ->
                    Appearing(episode.id, at, seen, Modifier.animateItem()) {
                        Episode(episode, next = episode.id == series.next?.id) { start(episode) }
                    }
                }
            }
        }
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

@Composable
private fun Episode(episode: EpisodeRow, next: Boolean, onPlay: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onPlay).padding(horizontal = 16.dp).testTag("episode"), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(STILL_WIDTH).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).border(1.dp, if (next) Cream else Line, RoundedCornerShape(8.dp))) {
            ServerImage(episode.still, Images.STILL, Modifier.fillMaxSize())
            episode.progress?.let { Progress(it, Modifier.align(Alignment.BottomCenter).padding(6.dp)) }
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
                if (episode.watched) Icon(Icons.Check, contentDescription = "Watched", tint = Muted, modifier = Modifier.size(14.dp))
            }
            episode.overview?.let { Text(it, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            if (episode.downloadable) DownloadButton(Downloadable(episode.id, episode = true))
        }
    }
}

private val STILL_WIDTH: Dp = 132.dp
