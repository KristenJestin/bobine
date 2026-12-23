package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.CollectionCard
import org.bobine.core.CollectionPage

// The server's collections (#240): the grid of them all, and a collection's page.

@Composable
internal fun CollectionsScreen(model: CollectionsModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar("Collections", back)
        when (val state = model.state) {
            Load.Loading -> LoadingGrid()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> if (state.value.isEmpty()) {
                Quiet("The server has no collection yet. Collections made on the server show here.")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(108.dp),
                    state = grid,
                    modifier = Modifier.fillMaxSize().testTag("collections-grid"),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(state.value, key = { it.id }) { card ->
                        CollectionTile(card, model, Modifier.animateItem()) { open(Page.Collection(card.id, card.name)) }
                    }
                }
            }
        }
    }
}

/** A collection in the grid: its poster (its own, else its first film's), its name, its count of films. */
@Composable
private fun CollectionTile(card: CollectionCard, model: CollectionsModel, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).border(1.dp, Line, RoundedCornerShape(10.dp))) {
            val poster = model.poster(card)
            ServerImage(poster, Images.POSTER, Modifier.fillMaxSize())
            if (poster == null) Initial(card.name)
        }
        Text(card.name, color = Cream, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        card.films?.let { Text(films(it), color = Muted, fontSize = 12.sp, maxLines = 1) }
    }
}

/** `1 film`, `3 films`. */
internal fun films(count: Int): String = if (count == 1) "1 film" else "$count films"

@Composable
internal fun CollectionScreen(model: CollectionModel, page: Page.Collection, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    AnimatedContent(model.state, contentKey = { it.javaClass }, label = "collection", modifier = Modifier.fillMaxSize().background(Ink)) { state ->
        when (state) {
            Load.Loading -> Column { Bar(page.name, back); LoadingGrid() }
            is Load.Failed -> Column { Bar(page.name, back); Failure(state) { model.load() } }
            is Load.Ready -> CollectionBody(state.value, scroll, open, back)
        }
    }
}

/** The backdrop and the name, the overview, then the films by year. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionBody(collection: CollectionPage, scroll: ScrollState, open: (Page) -> Unit, back: () -> Unit) {
    Column(
        Modifier.fillMaxSize().statusBarShade { scroll.canScrollBackward }.verticalScroll(scroll).windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 24.dp).testTag("collection"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f)) {
                ServerImage(collection.backdrop, Images.BACKDROP, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ink.copy(alpha = 0.35f), Color.Transparent, Ink))))
            }
            BackButton(back, Modifier.statusBarsPadding().padding(4.dp).clip(CircleShape).background(Ink.copy(alpha = 0.5f)))
            Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(collection.name, color = Cream, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp)
                Text(films(collection.films.size), color = Muted, fontSize = 13.sp)
            }
        }
        collection.overview?.let { Paragraph(it) }
        FlowRow(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            collection.films.forEach { card -> PosterCard(card, Modifier.width(108.dp)) { open(card.page()) } }
        }
    }
}
