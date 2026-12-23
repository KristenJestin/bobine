package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bobine.core.Card
import org.bobine.core.PersonPage

/** A person's page (#240): their photo and name, then their films and their series as poster grids. */
@Composable
internal fun PersonScreen(model: PersonModel, page: Page.Person, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar("", back)
        AnimatedContent(model.state, contentKey = { it.javaClass }, label = "person") { state ->
            when (state) {
                Load.Loading -> Column { Face(page); LoadingGrid() }
                is Load.Failed -> Column { Face(page); Failure(state) { model.load() } }
                is Load.Ready -> Titles(page, state.value, grid, open)
            }
        }
    }
}

@Composable
private fun Titles(page: Page.Person, titles: PersonPage, grid: LazyGridState, open: (Page) -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = grid,
        modifier = Modifier.fillMaxSize().testTag("person"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "face", span = { GridItemSpan(maxLineSpan) }) { Face(page, Modifier) }
        shelf("Films", titles.films, open)
        shelf("Series", titles.series, open)
        if (titles.films.isEmpty() && titles.series.isEmpty()) {
            item(key = "none", span = { GridItemSpan(maxLineSpan) }) { Quiet("Nothing of theirs on this server.") }
        }
    }
}

/** A heading over its posters, nothing when there are none. */
private fun LazyGridScope.shelf(heading: String, cards: List<Card>, open: (Page) -> Unit) {
    if (cards.isEmpty()) return
    item(key = "heading-$heading", span = { GridItemSpan(maxLineSpan) }) {
        Text(heading, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
    }
    items(cards, key = { "$heading-${it.key}" }) { card -> PosterCard(card) { open(card.page()) } }
}

/** The person's photo and name, as the face tapped showed them. */
@Composable
private fun Face(page: Page.Person, modifier: Modifier = Modifier.padding(horizontal = 16.dp)) {
    Row(modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(96.dp).clip(CircleShape).border(1.dp, Line, CircleShape)) {
            ServerImage(page.photo, Images.PHOTO, Modifier.fillMaxSize())
            if (page.photo == null) Initial(page.name)
        }
        Text(
            page.name,
            color = Cream,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 28.sp,
            modifier = Modifier.padding(start = 16.dp).testTag("person-name"),
        )
    }
}
