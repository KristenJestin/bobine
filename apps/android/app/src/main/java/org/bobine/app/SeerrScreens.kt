package org.bobine.app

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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.SeerrCard
import org.bobine.core.SeerrKind
import org.bobine.core.SeerrPerson
import org.bobine.core.SeerrTitle

// Seerr's pages (#246), with the desktop's words: Discover, a title's page, the search's last section.

private val ROW_POSTER = 118.dp

/** A title of Seerr: its TMDb poster, its pill over it ([label]), its title and caption under it. */
@Composable
internal fun SeerrPoster(card: SeerrCard, modifier: Modifier = Modifier, label: String? = card.status, onOpen: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen).testTag("seerr-${card.tmdb}"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))) {
            ServerImage(tmdbPicture(card.poster), Images.POSTER, Modifier.fillMaxSize())
            if (card.poster == null) Initial(card.title)
            label?.let { StatusPill(it, Modifier.align(Alignment.TopStart).padding(6.dp)) }
            // Its caption says `Film` or `Series` already: the mark is not said again.
            KindMark(movie = card.kind == SeerrKind.Movie, raised = false, Modifier.align(Alignment.BottomStart), said = false)
        }
        Text(card.title, color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(card.caption, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** What Seerr says of a title: `Pending`, `Available`, `In library`. */
@Composable
internal fun StatusPill(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier.clip(CircleShape).background(Cream.copy(alpha = 0.92f)).padding(horizontal = 8.dp, vertical = 3.dp),
        color = Ink,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
    )
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
}

/** A row of Discover: its heading, its titles sideways, each with its pill. */
@Composable
private fun SeerrRow(heading: String, cards: List<Pair<SeerrCard, String?>>, open: (Page) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading(heading, Modifier.padding(horizontal = 16.dp))
        // By position: Seerr may list a title twice.
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(cards) { (card, label) ->
                SeerrPoster(card, Modifier.width(ROW_POSTER), label) { open(card.page()) }
            }
        }
    }
}

/** Discover: Seerr's rows, then the viewer's requests. A title the server holds opens its own page. */
@Composable
internal fun DiscoverScreen(model: DiscoverModel, list: LazyListState, open: (Page) -> Unit, back: () -> Unit) {
    // Back from a title's page: what was asked there shows here.
    LaunchedEffect(model) { model.refresh() }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar("Discover", back)
        when (val rows = model.rows) {
            Load.Loading -> LoadingGrid()
            is Load.Failed -> Failure(rows) { model.load() }
            is Load.Ready -> LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().testTag("discover-page"),
                contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                items(rows.value.filter { it.cards.isNotEmpty() || it.error != null }, key = { it.heading }) { shelf ->
                    val error = shelf.error
                    if (error != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Heading(shelf.heading, Modifier.padding(horizontal = 16.dp))
                            Text(error, color = Danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    } else {
                        SeerrRow(shelf.heading, shelf.cards.map { it to it.status }, open)
                    }
                }
                item(key = "mine") { MyRequests(model, open) }
            }
        }
    }
}

/** My requests, at the end of Discover. */
@Composable
private fun MyRequests(model: DiscoverModel, open: (Page) -> Unit) {
    val tagged = Modifier.testTag("my-requests")
    when (val mine = model.mine) {
        Load.Loading -> Column(tagged) { Heading("My requests", Modifier.padding(horizontal = 16.dp)); Quiet("Loading…") }
        is Load.Failed -> Column(tagged, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading("My requests", Modifier.padding(horizontal = 16.dp))
            Text(mine.why, color = Danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }
        is Load.Ready -> if (mine.value.isEmpty()) {
            Column(tagged) { Heading("My requests", Modifier.padding(horizontal = 16.dp)); Quiet("No request yet. Titles you request from Discover show here.") }
        } else {
            SeerrRow("My requests", mine.value.map { it.card to it.label }, open, tagged)
        }
    }
}

/** "Not on your server": Seerr's titles for the same words, at the end of the search's results. */
@Composable
internal fun NotOnYourServer(cards: List<SeerrCard>, open: (Page) -> Unit) {
    if (cards.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("not-on-your-server"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Heading("Not on your server")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsOnce(cards, { "${it.kind}-${it.tmdb}" }) { card ->
                SeerrPoster(card, Modifier.width(108.dp)) { open(card.page()) }
            }
        }
    }
}

/** A title's page: what it is, its state, and Request; Open in library once the server holds it. */
@Composable
internal fun RequestScreen(model: RequestModel, title: String, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    Arriving(model.state, Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> TitlePlaceholder(back, title)
            is Load.Failed -> Column { Bar(title, back); Failure(state) { model.load() } }
            is Load.Ready -> RequestBody(state.value, model, scroll, open, back)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RequestBody(page: SeerrTitle, model: RequestModel, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarShade { scroll.canScrollBackward }.verticalScroll(scroll).windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 24.dp).testTag("request-page"),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        TitleHeader(
            page.title,
            page.facts,
            page.rating,
            back,
            backdrop = { ServerImage(tmdbPicture(page.backdrop ?: page.poster), Images.BACKDROP, it) },
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (page.genres.isNotEmpty()) Text(page.genres.joinToString(", "), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
            // The standard version's pill, then the 4K one's: Seerr keeps them apart.
            val ultraHd = page.ultraHd?.status
            if (page.status != null || ultraHd != null) {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    page.status?.let { StatusPill(it, Modifier.testTag("request-status")) }
                    ultraHd?.let { StatusPill(it, Modifier.testTag("request-status-4k")) }
                }
            }
            val library = page.libraryPage()
            if (library != null) {
                PlayButton("Open in library", Modifier.padding(horizontal = 16.dp).fillMaxWidth().testTag("request-open-library")) { open(library) }
            } else if (page.canRequest || page.ultraHd?.canRequest == true) {
                if (page.kind == SeerrKind.Tv) {
                    Text("Seasons", color = Cream, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 16.dp))
                    FlowRow(
                        Modifier.padding(horizontal = 16.dp).testTag("request-seasons"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        page.seasons.forEach { season ->
                            Pill(season.name, season.number in model.chosen, Modifier.testTag("season-${season.number}")) { model.toggle(season.number) }
                        }
                    }
                }
                val ready = !model.asking && model.choices.isNotEmpty()
                // The page's one wide button, as Play on a film's page (#309).
                Button(
                    onClick = { model.press() },
                    enabled = ready,
                    modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 48.dp).testTag("request-button"),
                    colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Ink, disabledContainerColor = Raised, disabledContentColor = Muted),
                    contentPadding = PaddingValues(horizontal = 22.dp),
                ) { Text(model.button, fontWeight = FontWeight.SemiBold) }
                if (model.choosing) QualitySheet(page.title, model)
            }
            model.error?.let { Text(it, color = Danger, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 16.dp).testTag("request-error")) }
            page.overview?.let { Paragraph(it) }
        }
        if (page.cast.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Heading("Cast", Modifier.padding(horizontal = 16.dp))
                Cast(page.cast)
            }
        }
    }
}

/** Standard or 4K: what the request asks for, when Seerr offers both. */
@Composable
private fun QualitySheet(title: String, model: RequestModel) {
    Sheet(title, model.button, "request-quality", onDismiss = { model.dismiss() }) {
        if (false in model.choices) SheetLine("Standard", null, "request-standard") { model.request(ultraHd = false) }
        if (true in model.choices) SheetLine("4K", null, "request-4k") { model.request(ultraHd = true) }
    }
}

@Composable
private fun Cast(cast: List<SeerrPerson>) {
    LazyRow(contentPadding = PaddingValues(horizontal = CAST_EDGE), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // No key: one person may be in the cast twice.
        items(cast) { person ->
            CastFace(person.name, person.character) {
                ServerImage(tmdbPicture(person.photo), Images.PHOTO, Modifier.fillMaxSize())
                if (person.photo == null) Initial(person.name)
            }
        }
    }
}
