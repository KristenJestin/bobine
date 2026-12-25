package org.bobine.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.Card
import org.bobine.core.CollectionRow
import org.bobine.core.Director
import org.bobine.core.FilmPage
import org.bobine.core.LibraryKind
import org.bobine.core.Person
import org.bobine.core.Track
import org.bobine.core.Version

/** A section of a page: its [heading], [aside] at its right (under it when the line is full), then [content]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Section(heading: String, aside: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(heading, color = Cream, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 10.dp))
            aside?.let { Box(Modifier.align(Alignment.CenterVertically)) { it() } }
        }
        content()
    }
}

@Composable
internal fun FilmScreen(model: FilmModel, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    Arriving(model.state, Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> TitlePlaceholder(back)
            is Load.Failed -> Column { Bar("", back); Failure(state) { model.load() } }
            is Load.Ready -> FilmBody(state.value, model, scroll, open, back)
        }
    }
}

/**
 * A film's page (#283): the large top, Play the width of the page, the actions on one line, the
 * overview, the tracks' line, the cast, the collection.
 */
@Composable
private fun FilmBody(film: FilmPage, model: FilmModel, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    val version = film.versions.getOrNull(model.version.coerceIn(0, (film.versions.size - 1).coerceAtLeast(0)))
    var sheet by remember(film.id) { mutableStateOf(false) }
    if (sheet && film.versions.isNotEmpty()) {
        TracksSheet(film.versions, model.version, model.downloaded, onChoose = { model.version = it }) { sheet = false }
    }
    Column(
        Modifier.fillMaxSize().statusBarShade { scroll.canScrollBackward }.verticalScroll(scroll).windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 24.dp).testTag("film"),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Header(film.backdrop, film.poster, film.title, filmFacts(film.year, film.minutes, film.ageRating, film.versions), film.rating, back, logo = film.logo) {
            if (film.genres.isNotEmpty()) Genres(film.genres, LibraryKind.Films, open)
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // What a press changed shows at once, before the server answers.
            val marks = LocalMarks.current
            val watched = marks?.shown(film.id, Mark.Watched, film.watched) ?: film.watched
            val inList = marks?.shown(film.id, Mark.MyList, film.favourite) ?: film.favourite
            val progress = marks.progress(film)
            progress?.let { done ->
                Row(Modifier.testTag("progress"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Progress(done, Modifier.weight(1f))
                    Text(timeLeft(film.minutes, done) ?: "${(done * 100).toInt()}% watched", color = Muted, fontSize = 12.sp)
                }
            }
            if (marks == null && film.watched) Watched()
            val play = LocalPlay.current
            if (version != null) {
                // Resume plays from where the server says the viewer stopped, never asked (#308).
                PlayButton(if (progress != null) "Resume" else "Play", Modifier.fillMaxWidth().testTag("play")) {
                    play(PlayRequest(film.id, version.id))
                }
            }
            // Watchlist (#338), Favorite, Watched, Start over (in progress, #308), Trailer and
            // Download, as on the desktop, in equal columns; an action the film has not leaves no hole.
            ActionLine(Modifier.fillMaxWidth().testTag("film-actions")) {
                val column = Modifier.weight(1f)
                if (marks != null) {
                    // Only while a watchlist is chosen (#338).
                    model.inWatchlist?.let { listed -> WatchlistAction(film.id, listed, film.watched, marks, column) }
                    IconAction("Favorite", favoriteIcon(inList), inList, "my-list", column) {
                        marks.toggleListed(film.id, film.favourite)
                    }
                    IconAction("Watched", watchedIcon(watched), watched, "watched", column) {
                        marks.toggleWatched(film.id, film.watched)
                    }
                }
                if (version != null && progress != null) {
                    IconAction("Start over", Icons.StartOver, null, "start-over", column) {
                        play(PlayRequest(film.id, version.id, fromStart = true))
                    }
                }
                film.trailer?.let { TrailerAction(film.id, it, column) }
                if (film.downloadable && LocalDownloads.current != null) DownloadButton(Downloadable(film.id, version = version?.id), column)
            }
            film.overview?.let { Overview(it) }
            if (version != null) TracksLine(tracksLine(version, film.versions.size > 1)) { sheet = true }
        }
        if (film.cast.isNotEmpty() || film.directors.isNotEmpty()) {
            val directors: (@Composable () -> Unit)? = if (film.directors.isNotEmpty()) {
                { Directors(film.directors, open) }
            } else {
                null
            }
            // Without a cast, the directors' line alone: no heading over nothing.
            if (film.cast.isEmpty()) {
                Box(Modifier.padding(horizontal = 16.dp)) { Directors(film.directors, open) }
            } else {
                Section("Cast", aside = directors) { Cast(film.cast, open) }
            }
        }
        model.collection?.takeIf { it.films.isNotEmpty() }?.let { row -> InCollection(row, open) }
        if (film.similar.isNotEmpty()) SimilarTitles(film.similar, open)
    }
}

/**
 * The genres as words separated by commas, each opening the library's grid on it (#240); plain
 * words when the Home lists no library of that [kind].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Genres(genres: List<String>, kind: LibraryKind, open: (Page) -> Unit) {
    val libraries = LocalLibraries.current
    val opens = libraries.any { it.kind == kind }
    FlowRow(Modifier.testTag("genres")) {
        genres.forEachIndexed { at, genre ->
            Text(
                genre,
                color = Muted,
                fontSize = 13.sp,
                modifier = if (opens) Modifier.clickable { genrePage(libraries, kind, genre)?.let(open) } else Modifier,
            )
            if (at < genres.lastIndex) Text(", ", color = Muted, fontSize = 13.sp)
        }
    }
}

/** `Directed by Ines Varga`: a name the server gave an id opens that person's page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Directors(directors: List<Director>, open: (Page) -> Unit) {
    FlowRow(Modifier.testTag("directors"), verticalArrangement = Arrangement.Center) {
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

/**
 * A title's overview on [lines] lines; a tap unfolds it whole, and folds it again. A short one
 * offers nothing to tap.
 */
@Composable
internal fun Overview(text: String, lines: Int = 3, modifier: Modifier = Modifier) {
    var unfolded by remember(text) { mutableStateOf(false) }
    var longer by remember(text) { mutableStateOf(false) }
    Text(
        text,
        color = Cream.copy(alpha = 0.86f),
        fontSize = 14.sp,
        maxLines = if (unfolded) Int.MAX_VALUE else lines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!unfolded && it.hasVisualOverflow) longer = true },
        modifier = modifier.fillMaxWidth().animateContentSize().testTag("overview")
            .then(if (longer) Modifier.clickable(onClickLabel = if (unfolded) "Fold" else "Unfold") { unfolded = !unfolded } else Modifier),
    )
}

/** One line for the tracks: `Audio and subtitles`, [summary] under it; a tap opens their sheet. */
@Composable
private fun TracksLine(summary: String, onOpen: () -> Unit) {
    Column {
        HorizontalDivider(color = Line)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onOpen).padding(vertical = 10.dp).testTag("tracks"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Subtitles, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text("Audio and subtitles", color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(summary, color = Muted, fontSize = 13.sp)
            }
            Icon(Icons.Forward, contentDescription = null, tint = Muted, modifier = Modifier.size(16.dp))
        }
        HorizontalDivider(color = Line)
    }
}

/**
 * The tracks' sheet: with several versions, the choice first, the one [downloaded] said; then each audio track and each
 * subtitle of the version [chosen], the language on the left, the format on the right.
 */
@Composable
private fun TracksSheet(versions: List<Version>, chosen: Int, downloaded: String?, onChoose: (Int) -> Unit, onDismiss: () -> Unit) {
    val version = versions[chosen.coerceIn(versions.indices)]
    Sheet("Audio and subtitles", null, "tracks-sheet", onDismiss) {
        if (versions.size > 1) {
            SheetHeading("Version")
            versions.forEachIndexed { at, shown ->
                SheetLine(shown.name, versionNote(shown, downloaded), "version", chosen = at == chosen) { onChoose(at) }
            }
        }
        SheetHeading("Audio")
        version.audio.ifEmpty { listOf(Track("None", "")) }.forEach { SheetLine(it.language, it.format, "track") }
        SheetHeading("Subtitles")
        version.subtitles.ifEmpty { listOf(Track("None", "")) }.forEach { SheetLine(it.language, it.format, "track") }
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
        PosterRow(row.films, open)
    }
}

/** The titles the server suggests beside a film or a series (#374), the last row of its page. */
@Composable
internal fun SimilarTitles(cards: List<Card>, open: (Page) -> Unit) {
    Box(Modifier.testTag("similar")) {
        Section("Similar titles") { PosterRow(cards, open) }
    }
}

/**
 * A page's row of posters, sideways: a tap opens the title's page, a long press its actions. All of
 * the page's own kind, so none says it (#385).
 */
@Composable
private fun PosterRow(cards: List<Card>, open: (Page) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsOnce(cards, { it.key }) { card ->
            PosterCard(card, Modifier.width(118.dp), kinds = false) { open(card.page()) }
        }
    }
}

/**
 * The page's main action: Play or Resume, the brand's red, a thumb's height; [detail] under
 * its words, a series' episode's title.
 */
@Composable
internal fun PlayButton(label: String, modifier: Modifier = Modifier, detail: String? = null, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Coral, contentColor = Ink),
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
internal fun Watched(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Check, contentDescription = null, tint = Cream, modifier = Modifier.size(16.dp))
        Text("Watched", color = Cream, fontSize = 13.sp)
    }
}

/** The faces of a cast: a tap opens the person's page (#240). */
@Composable
internal fun Cast(cast: List<Person>, open: (Page) -> Unit) {
    LazyRow(Modifier.testTag("cast"), contentPadding = PaddingValues(horizontal = CAST_EDGE), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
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
        Box(Modifier.size(FACE).clip(CircleShape).border(1.dp, Line, CircleShape).testTag("cast-face")) { photo() }
        Text(name, color = Cream, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        role?.let { Text(it, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
    }
}

/** A face's width: room on one line for most names. */
private val CAST_WIDTH = 92.dp

/** A face's photo. */
private val FACE = 72.dp

/**
 * Where a cast's row starts and ends: its first face at 16 dp, aligned with the page (#309), the
 * name under it, wider than the face, taking the rest of the margin.
 */
internal val CAST_EDGE = 16.dp - (CAST_WIDTH - FACE) / 2
