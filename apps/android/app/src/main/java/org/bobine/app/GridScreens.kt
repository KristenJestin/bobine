package org.bobine.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import org.bobine.core.LibraryAsk
import org.bobine.core.LibrarySort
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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

/** What a library's sheet offers: its order, its genres, its decades. */
private enum class Sheet { Sort, Genre, Decade }

/** The alphabet along a grid by title: `#` for titles that do not start with a letter, then A to Z. */
internal val LETTERS = listOf('#') + ('A'..'Z')

@Composable
internal fun LibraryScreen(
    model: LibraryModel,
    grid: LazyGridState,
    open: (Page) -> Unit,
    back: () -> Unit,
    /** The library's name, or the genre a film's page opened it on (#240). */
    title: String = model.library.name,
) {
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    BackHandler(enabled = sheet != null) { sheet = null }
    // The page of the first place in view, or a dozen posters ahead, that has no poster yet.
    LaunchedEffect(model) {
        snapshotFlow {
            val shown = grid.layoutInfo.visibleItemsInfo
            val first = shown.firstOrNull()?.index ?: 0
            val last = (shown.lastOrNull()?.index ?: 0) + 12
            (first..last).firstOrNull { it < model.slots.size && model.slots[it] == null }
        }
            .distinctUntilChanged()
            .collect { empty -> empty?.let { model.need(it) } }
    }
    LaunchedEffect(model.target) {
        model.target?.let {
            grid.requestScrollToItem(it)
            model.arrived()
        }
    }
    val ask = model.ask
    val letters = ask.sort == LibrarySort.Title
    Box(Modifier.fillMaxSize().background(Ink)) {
        Column(Modifier.fillMaxSize()) {
            Bar(title, back) {
                model.total?.let { Text("$it", color = Muted, fontSize = 13.sp, modifier = Modifier.padding(end = 16.dp).testTag("count")) }
            }
            Tools(ask, sheet = { sheet = it; if (it != Sheet.Sort) model.loadChoices() }, change = model::change, clear = model::clear)
            val failed = model.failure
            Box(Modifier.fillMaxSize()) {
                when {
                    model.slots.isEmpty() && failed != null -> Failure(failed) { model.retry() }
                    model.total == null -> LoadingGrid()
                    model.slots.isEmpty() && ask.narrowed -> NothingMatches { model.clear() }
                    model.slots.isEmpty() -> Quiet("This library is empty.")
                    else -> SlotGrid(model.slots, grid, open, end = if (letters) ALPHABET + 8.dp else 16.dp) {
                        if (failed != null) Failure(failed) { model.retry() }
                    }
                }
                if (letters && model.slots.isNotEmpty()) Alphabet { model.jump(it) }
            }
        }
        LibrarySheet(sheet, model, close = { sheet = null })
    }
}

/** The line of pills under a library's title: its order, then what narrows it, then Clear. */
@Composable
private fun Tools(ask: LibraryAsk, sheet: (Sheet) -> Unit, change: (LibraryAsk) -> Unit, clear: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Pill(ask.sort.label, selected = false, Modifier.testTag("pill-sort")) { sheet(Sheet.Sort) }
        Pill("Unwatched", selected = ask.unwatched, Modifier.testTag("pill-unwatched")) { change(ask.copy(unwatched = !ask.unwatched)) }
        Pill(ask.genre ?: "Genre", selected = ask.genre != null, Modifier.testTag("pill-genre")) { sheet(Sheet.Genre) }
        Pill(ask.decade?.let(::decade) ?: "Decade", selected = ask.decade != null, Modifier.testTag("pill-decade")) { sheet(Sheet.Decade) }
        AnimatedVisibility(ask.narrowed, enter = fadeIn(), exit = fadeOut()) {
            Pill("Clear", selected = false, Modifier.testTag("pill-clear"), onClick = clear)
        }
    }
}

/** `1990s`. */
internal fun decade(year: Int) = "${year}s"

@Composable
private fun NothingMatches(clear: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Nothing matches these filters.", color = Muted, fontSize = 14.sp)
        Pill("Clear", selected = false, onClick = clear)
    }
}

/** A library's posters at their place, a quiet card where one is not there yet. */
@Composable
private fun SlotGrid(
    slots: List<Card?>,
    grid: LazyGridState,
    open: (Page) -> Unit,
    end: Dp,
    footer: @Composable () -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = grid,
        modifier = Modifier.fillMaxSize().testTag("grid"),
        contentPadding = PaddingValues(start = 16.dp, end = end, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // By place: a poster that comes twice while the library changes never breaks the grid.
        items(slots.size, key = { it }) { at ->
            val card = slots[at]
            if (card != null) PosterCard(card) { open(card.page()) } else EmptyPoster()
        }
        item(span = { GridItemSpan(maxLineSpan) }) { footer() }
    }
}

@Composable
private fun EmptyPoster() {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Raised))
        Spacer(Modifier.height(36.dp))
    }
}

private val ALPHABET = 24.dp

/**
 * The alphabet along the grid's right edge: a finger on it, or sliding along it, jumps to that
 * letter, shown large beside the finger.
 */
@Composable
private fun BoxScope.Alphabet(jump: (Char) -> Unit) {
    var touched by remember { mutableStateOf<Char?>(null) }
    var finger by remember { mutableFloatStateOf(0f) }
    Column(
        Modifier
            .align(Alignment.TopEnd)
            .width(ALPHABET)
            .fillMaxHeight()
            .padding(vertical = 8.dp)
            .pointerInput(Unit) {
                fun at(y: Float) = LETTERS[(y / size.height * LETTERS.size).toInt().coerceIn(0, LETTERS.lastIndex)]
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    finger = down.position.y
                    var letter = at(finger)
                    touched = letter
                    jump(letter)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        change.consume()
                        finger = change.position.y
                        val now = at(finger)
                        if (now != letter) {
                            letter = now
                            touched = now
                            jump(now)
                        }
                    }
                    touched = null
                }
            }
            .testTag("alphabet"),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LETTERS.forEach { letter ->
            Text("$letter", color = if (letter == touched) Cream else Muted, fontSize = 10.sp, fontWeight = FontWeight.Medium)
        }
    }
    touched?.let { letter ->
        val half = with(LocalDensity.current) { 32.dp.toPx() }
        val top = with(LocalDensity.current) { 8.dp.toPx() }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(-(ALPHABET + 16.dp).roundToPx(), (top + finger - half).toInt()) }
                .size(64.dp)
                .clip(CircleShape)
                .background(Raised)
                .border(1.dp, Line, CircleShape)
                .testTag("letter"),
            contentAlignment = Alignment.Center,
        ) {
            Text("$letter", color = Cream, fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The sheet of [sheet]'s choices from the bottom, the current one checked; a tap outside closes it. */
@Composable
private fun BoxScope.LibrarySheet(sheet: Sheet?, model: LibraryModel, close: () -> Unit) {
    // The sheet that slides away still shows what it showed.
    var last by remember { mutableStateOf(Sheet.Sort) }
    if (sheet != null) last = sheet
    val heading = when (last) {
        Sheet.Sort -> "SORT BY"
        Sheet.Genre -> "GENRE"
        Sheet.Decade -> "DECADE"
    }
    ChoiceSheet(sheet != null, heading, close) {
        val ask = model.ask
        val choose: (LibraryAsk) -> Unit = { model.change(it); close() }
        when (last) {
            Sheet.Sort -> LibrarySort.entries.forEach { sort ->
                Choice(sort.label, ask.sort == sort) { choose(ask.copy(sort = sort)) }
            }
            Sheet.Genre, Sheet.Decade -> when (val choices = model.choices) {
                null, Load.Loading -> Quiet("Loading…")
                is Load.Failed -> Failure(choices) { model.loadChoices() }
                is Load.Ready -> if (last == Sheet.Genre) {
                    Choice("All genres", ask.genre == null) { choose(ask.copy(genre = null)) }
                    choices.value.genres.forEach { genre ->
                        Choice(genre, ask.genre == genre) { choose(ask.copy(genre = genre)) }
                    }
                } else {
                    Choice("All decades", ask.decade == null) { choose(ask.copy(decade = null)) }
                    choices.value.decades.forEach { year ->
                        Choice(decade(year), ask.decade == year) { choose(ask.copy(decade = year)) }
                    }
                }
            }
        }
    }
}

/**
 * A sheet of choices from the bottom under its [heading], over a veil: a tap outside closes it.
 * The library's (its order, its genres, its decades) and My list's sort (#285).
 */
@Composable
internal fun BoxScope.ChoiceSheet(shown: Boolean, heading: String, close: () -> Unit, choices: @Composable () -> Unit) {
    AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f))
                .pointerInput(Unit) { detectTapGestures { close() } },
        )
    }
    AnimatedVisibility(
        shown,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(Raised)
                .border(1.dp, Line, shape)
                .pointerInput(Unit) { detectTapGestures {} }
                .navigationBarsPadding()
                .padding(vertical = 12.dp)
                .testTag("sheet"),
        ) {
            Text(
                heading,
                Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
                color = Muted,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { choices() }
        }
    }
}

/** A line of a sheet, ticked when it is the one chosen. */
@Composable
internal fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Line else Color.Transparent)
            .selectable(selected = selected, onClick = onClick)
            .height(48.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(28.dp)) {
            if (selected) Icon(Icons.Check, contentDescription = null, tint = Cream, modifier = Modifier.size(18.dp))
        }
        Text(label, color = Cream, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun CardsScreen(model: RowModel, grid: LazyGridState, open: (Page) -> Unit, back: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Ink)) {
        Bar(model.row.heading, back)
        Arriving(model.shown) { state ->
            when (state) {
                Load.Loading -> LoadingGrid()
                is Load.Failed -> Failure(state) { model.load() }
                is Load.Ready -> if (state.value.isEmpty()) Quiet("Nothing here any more.") else PosterGrid(state.value, grid, open)
            }
        }
    }
}

@Composable
internal fun SearchScreen(model: SearchModel, grid: LazyGridState, open: (Page) -> Unit, back: (() -> Unit)?, keyboard: Int = 0) {
    val focus = remember { FocusRequester() }
    val keys = LocalSoftwareKeyboardController.current
    // The words and where the cursor is; the words are the model's (Clear, a page made again).
    var field by remember { mutableStateOf(TextFieldValue(model.query, TextRange(model.query.length))) }
    if (field.text != model.query) field = TextFieldValue(model.query, TextRange(model.query.length))
    LaunchedEffect(Unit) { model.refreshElsewhere() }
    // Each tap on Search in the bar (#300), shown or not: the field, the keyboard, the words
    // typed before selected. Not on the way back from a title, nor at a turn of the screen.
    LaunchedEffect(keyboard) {
        if (keyboard > model.keyboardAnswered) {
            model.keyboardAnswered = keyboard
            field = field.copy(selection = TextRange(0, field.text.length))
            focus.requestFocus()
            keys?.show()
        }
    }
    // The results end above the keyboard.
    Column(Modifier.fillMaxSize().background(Ink).imePadding()) {
        Row(
            // A place of the bar (#238) has no Back.
            Modifier.fillMaxWidth().statusBarsPadding().padding(start = if (back == null) 16.dp else 4.dp, end = 16.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back != null) BackButton(back)
            OutlinedTextField(
                value = field,
                onValueChange = {
                    val typed = it.text != model.query
                    field = it
                    if (typed) model.type(it.text)
                },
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
        Arriving(model.results) { results ->
            when (results) {
                null -> Quiet("Search the server's films and series by their title.")
                Load.Loading -> LoadingGrid()
                is Load.Failed -> Failure(results) { model.type(model.query) }
                is Load.Ready -> {
                    val elsewhere = model.elsewhere
                    if (results.value.isEmpty() && elsewhere.isEmpty()) {
                        Quiet("Nothing matches “${model.query.trim()}”.")
                    } else {
                        // Seerr's titles end the results, once it answered (#246).
                        PosterGrid(results.value, grid, open) { NotOnYourServer(elsewhere, open) }
                    }
                }
            }
        }
    }
}
