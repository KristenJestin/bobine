package org.bobine.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import org.bobine.core.Card

// A library, a row's See all, the search: grids of posters.

@Composable
private fun PosterGrid(
    cards: List<Card>,
    grid: LazyGridState,
    open: (Page) -> Unit,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit = {},
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = grid,
        modifier = modifier.fillMaxSize().testTag("grid"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(cards, key = { it.key }) { card ->
            PosterCard(card, Modifier.animateItem()) { open(card.page()) }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { footer() }
    }
}

@Composable
internal fun LibraryScreen(model: LibraryModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    // The next page is asked while a dozen posters are still ahead.
    LaunchedEffect(model) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
            .distinctUntilChanged()
            .collect { last -> if (last >= model.cards.size - 12) model.more() }
    }
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar(if (model.newest) "Recently added in ${model.library.name}" else model.library.name, back) {
            model.total?.let { Text("$it", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(end = 16.dp)) }
        }
        val failed = model.failure
        when {
            model.cards.isEmpty() && failed != null -> Failure(failed) { model.more() }
            model.cards.isEmpty() && model.total == null -> LoadingGrid()
            model.cards.isEmpty() -> Quiet("This library is empty.")
            else -> PosterGrid(model.cards, grid, open) {
                if (failed != null) Failure(failed) { model.more() }
            }
        }
    }
}

@Composable
internal fun CardsScreen(model: RowModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar(model.row.heading, back)
        when (val state = model.state) {
            Load.Loading -> LoadingGrid()
            is Load.Failed -> Failure(state) { model.load() }
            is Load.Ready -> if (state.value.isEmpty()) Quiet("Nothing here any more.") else PosterGrid(state.value, grid, open)
        }
    }
}

@Composable
internal fun SearchScreen(model: SearchModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!model.keyboardAsked) {
            model.keyboardAsked = true
            focus.requestFocus()
        }
    }
    // The results end above the keyboard.
    Column(Modifier.fillMaxSize().background(Ink).imePadding()) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(back)
            OutlinedTextField(
                value = model.query,
                onValueChange = { model.type(it) },
                modifier = Modifier.weight(1f).focusRequester(focus).testTag("search-field"),
                placeholder = { Text("Films and series", color = Muted) },
                leadingIcon = { Icon(Icons.Search, contentDescription = null, tint = Muted) },
                trailingIcon = {
                    if (model.query.isNotEmpty()) {
                        IconButton(onClick = { model.type("") }) { Icon(Icons.Clear, contentDescription = "Clear", tint = Muted) }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                shape = CircleShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Cream,
                    unfocusedBorderColor = Line,
                    cursorColor = Cream,
                    focusedTextColor = Cream,
                    unfocusedTextColor = Cream,
                ),
            )
        }
        AnimatedContent(model.results, contentKey = { it?.javaClass }, label = "results") { results ->
            when (results) {
                null -> Quiet("Search the server's films and series by their title.")
                Load.Loading -> LoadingGrid()
                is Load.Failed -> Failure(results) { model.type(model.query) }
                is Load.Ready ->
                    if (results.value.isEmpty()) Quiet("Nothing matches “${model.query.trim()}”.") else PosterGrid(results.value, grid, open)
            }
        }
    }
}
