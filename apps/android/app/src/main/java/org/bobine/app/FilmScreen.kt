package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.CollectionRow
import org.bobine.core.Director
import org.bobine.core.LibraryKind
import org.bobine.core.Version
import org.bobine.core.FilmPage
import org.bobine.core.Person

@Composable
internal fun Section(heading: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(heading, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp))
        content()
    }
}

@Composable
internal fun FilmScreen(model: FilmModel, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    AnimatedContent(model.state, contentKey = { it.javaClass }, label = "film", modifier = Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> Column { Bar("", back); LoadingGrid() }
            is Load.Failed -> Column { Bar("", back); Failure(state) { model.load() } }
            is Load.Ready -> FilmBody(state.value, model, scroll, open, back)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilmBody(film: FilmPage, model: FilmModel, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarShade { scroll.canScrollBackward }.verticalScroll(scroll).windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 24.dp).testTag("film"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Header(film.backdrop, film.poster, film.title, facts(film.year, film.minutes, film.ageRating), film.rating, back)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (film.genres.isNotEmpty()) Genres(film.genres, LibraryKind.Films, open)
            // What a press changed shows at once, before the server answers.
            val marks = LocalMarks.current
            val watched = marks?.shown(film.id, Mark.Watched, film.watched) ?: film.watched
            val inList = marks?.shown(film.id, Mark.MyList, film.favourite) ?: film.favourite
            val progress = film.progress.takeUnless { watched }
            progress?.let { done ->
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Progress(done, Modifier.width(140.dp))
                    Text("${(done * 100).toInt()}% watched", color = Muted, fontSize = 12.sp)
                }
            }
            if (marks == null && film.watched) Watched(Modifier.padding(horizontal = 16.dp))
            // Play first, the main action, the one filled; then My list, Watched, Trailer and
            // Download, as on the desktop. On a narrow phone with a large font they wrap, never cut.
            FlowRow(
                Modifier.padding(horizontal = 16.dp).testTag("film-actions"),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val centred = Modifier.align(Alignment.CenterVertically)
                if (film.versions.isNotEmpty()) {
                    val play = LocalPlay.current
                    val version = film.versions[model.version.coerceIn(film.versions.indices)]
                    // Resume or From the start is asked once the server said where the viewer stopped.
                    PlayButton(if (progress != null) "Resume" else "Play", centred.testTag("play")) {
                        play(PlayRequest(film.id, version.id))
                    }
                }
                if (marks != null) {
                    IconAction("My list", if (inList) Icons.Check else Icons.Plus, inList, "my-list", centred) {
                        marks.toggleListed(film.id, film.favourite)
                    }
                    IconAction("Watched", if (watched) Icons.Check else Icons.CheckRing, watched, "watched", centred) {
                        marks.toggleWatched(film.id, film.watched)
                    }
                }
                film.trailer?.let { TrailerAction(film.id, it, centred) }
                if (film.downloadable) DownloadButton(Downloadable(film.id, version = film.versions.getOrNull(model.version)?.id), centred, stacked = true)
            }
            film.overview?.let { Paragraph(it) }
            if (film.directors.isNotEmpty()) Directors(film.directors, open)
        }
        if (film.versions.isNotEmpty()) {
            val version = film.versions[model.version.coerceIn(film.versions.indices)]
            val several = film.versions.size > 1
            // One version: one line, which a tap unfolds to its tracks.
            var unfolded by remember(film.id) { mutableStateOf(false) }
            if (several) {
                Section("Versions") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(film.versions, key = { _, shown -> shown.id }) { at, shown ->
                            Pill(shown.name, selected = at == model.version) { model.version = at }
                        }
                    }
                }
            } else {
                Section("Version") {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = if (unfolded) "Fold" else "Unfold") { unfolded = !unfolded }
                            .padding(horizontal = 16.dp, vertical = 4.dp).testTag("version-line"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(versionLine(version), color = Cream.copy(alpha = 0.85f), fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f))
                        Icon(Icons.Unfold, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp).rotate(if (unfolded) 180f else 0f))
                    }
                }
            }
            AnimatedVisibility(several || unfolded, enter = fadeIn(tween(220)) + expandVertically(), exit = fadeOut(tween(160)) + shrinkVertically()) {
                AnimatedContent(version, contentKey = { it.id }, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "tracks") { shown ->
                    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        Tracks("Audio", shown.audio)
                        Tracks("Subtitles", shown.subtitles.ifEmpty { listOf("None") })
                    }
                }
            }
        }
        model.collection?.takeIf { it.films.isNotEmpty() }?.let { row -> InCollection(row, open) }
        if (film.cast.isNotEmpty()) Section("Cast") { Cast(film.cast, open) }
    }
}

/**
 * The genres, each a pill that opens the library's grid on it (#240); a plain line when the Home
 * lists no library of that [kind].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Genres(genres: List<String>, kind: LibraryKind, open: (Page) -> Unit) {
    val libraries = LocalLibraries.current
    if (libraries.none { it.kind == kind }) {
        Text(genres.joinToString(", "), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        return
    }
    FlowRow(
        Modifier.padding(horizontal = 16.dp).testTag("genres"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        genres.forEach { genre ->
            Pill(genre, selected = false) { genrePage(libraries, kind, genre)?.let(open) }
        }
    }
}

/** `Directed by Ines Varga`: a name the server gave an id opens that person's page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Directors(directors: List<Director>, open: (Page) -> Unit) {
    FlowRow(Modifier.padding(horizontal = 16.dp).testTag("directors"), verticalArrangement = Arrangement.Center) {
        Text("Directed by ", color = Muted, fontSize = 13.sp)
        directors.forEachIndexed { at, director ->
            val id = director.id
            Text(
                director.name + if (at < directors.lastIndex) ", " else "",
                color = if (id != null) Cream else Muted,
                fontSize = 13.sp,
                modifier = if (id != null) Modifier.clickable { open(Page.Person(id, director.name)) } else Modifier,
            )
        }
    }
}

/** The other films of the film's collection, by year; the heading opens the collection's page. */
@Composable
private fun InCollection(row: CollectionRow, open: (Page) -> Unit) {
    Column(Modifier.fillMaxWidth().testTag("in-collection"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable { open(Page.Collection(row.id, row.name)) }.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("In this collection", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(row.name, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(row.films, key = { it.key }) { card ->
                PosterCard(card, Modifier.width(118.dp)) { open(card.page()) }
            }
        }
    }
}

/**
 * The page's main action: Play or Resume, the accent's ground, a thumb's height; [detail] under
 * its words, a series' episode's title.
 */
@Composable
internal fun PlayButton(label: String, modifier: Modifier = Modifier, detail: String? = null, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Ink),
        contentPadding = PaddingValues(start = 18.dp, end = 22.dp, top = if (detail != null) 6.dp else 0.dp, bottom = if (detail != null) 6.dp else 0.dp),
    ) {
        Icon(Icons.Play, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(label, fontWeight = FontWeight.SemiBold)
            detail?.let { Text(it, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun Tracks(heading: String, tracks: List<String>) {
    Section(heading) {
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tracks.forEach { Text(it, color = Cream.copy(alpha = 0.85f), fontSize = 14.sp) }
        }
    }
}

@Composable
internal fun Watched(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Check, contentDescription = null, tint = Cream, modifier = Modifier.size(16.dp))
        Text("Watched", color = Cream, fontSize = 13.sp)
    }
}

/** The faces of a cast: a tap opens the person's page (#240). */
@Composable
internal fun Cast(cast: List<Person>, open: (Page) -> Unit) {
    LazyRow(Modifier.testTag("cast"), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // No key: one person may be in the cast twice, an actor who also directed.
        items(cast) { person ->
            CastFace(person.name, person.role, Modifier.clip(RoundedCornerShape(10.dp)).clickable { open(person.page()) }) {
                ServerImage(person.photo, Images.PHOTO, Modifier.fillMaxSize())
                if (person.photo == null) Initial(person.name)
            }
        }
    }
}

/**
 * A face of a cast, on a title's page and on Seerr's: its [photo], then the name and the [role],
 * each on one line, centred, cut when long (#282). The whole name is in the line's words, which a
 * screen reader says, and on the person's page.
 */
@Composable
internal fun CastFace(name: String, role: String?, modifier: Modifier = Modifier, photo: @Composable () -> Unit) {
    Column(modifier.width(CAST_WIDTH), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(72.dp).clip(CircleShape).border(1.dp, Line, CircleShape)) { photo() }
        Text(name, color = Cream, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        role?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
    }
}

/** A face's width: room on one line for most names. */
private val CAST_WIDTH = 92.dp
