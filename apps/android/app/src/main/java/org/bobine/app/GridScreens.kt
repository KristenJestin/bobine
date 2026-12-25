package org.bobine.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
        itemsOnce(cards, { it.key }) { card ->
            PosterCard(card, Modifier.animateItem()) { open(card.page()) }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { footer() }
    }
}

/** What a library's tools open in a sheet: its order, its genres, its decades. */
private enum class Tool { Sort, Genre, Decade }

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
    var sheet by remember { mutableStateOf<Tool?>(null) }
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
            Tools(ask, open = { sheet = it; if (it != Tool.Sort) model.loadChoices() }, change = model::change)
            val failed = model.failure
            Box(Modifier.fillMaxSize()) {
                when {
                    model.slots.isEmpty() && failed != null -> Failure(failed) { model.retry() }
                    model.total == null -> LoadingGrid()
                    model.slots.isEmpty() && ask.narrowed -> NothingMatches { model.clear() }
                    model.slots.isEmpty() -> Quiet("This library is empty. What is added to it on the server shows here.")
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

/**
 * The line of tools under a page's title (#301): the filters as chips at the left, which scroll
 * sideways when they are long, the order's icon at the right, always in sight, and the line that
 * says the order under them.
 */
@Composable
private fun Tools(ask: LibraryAsk, open: (Tool) -> Unit, change: (LibraryAsk) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).testTag("tools"), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SwitchChip("Unwatched", ask.unwatched, "unwatched") { change(ask.copy(unwatched = it)) }
            ListChip("Genre", ask.genre, "genre", open = { open(Tool.Genre) }) { change(ask.copy(genre = null)) }
            ListChip("Decade", ask.decade?.let(::decade), "decade", open = { open(Tool.Decade) }) { change(ask.copy(decade = null)) }
        }
        Spacer(Modifier.width(4.dp))
        SortButton { open(Tool.Sort) }
    }
    SortedLine(ask.sort.line)
}

/** The order's icon, at the right of a page's tools: a library's, a genre's, My list's. */
@Composable
internal fun SortButton(onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onClick).testTag("sort"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Sort, contentDescription = "Sort", tint = Muted, modifier = Modifier.size(20.dp))
    }
}

/** The line under a page's tools that says its order: `Title, A to Z`. */
@Composable
internal fun SortedLine(line: String) {
    Text(line, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp).testTag("sorted"))
}

private val CHIP = RoundedCornerShape(9.dp)

/** How far a chip's face stands from its touch area, above and below: 34 dp drawn in 48. */
private val CHIP_INSET = 7.dp

/**
 * A chip of the tools: squarer than a pill that opens a page, outlined when off, filled when
 * [on]. Its face is drawn [CHIP_INSET] inside its height, so each part a finger presses
 * ([ChipPart]) is 48 dp high; with a large font the face grows with its words.
 */
@Composable
private fun Chip(on: Boolean, content: @Composable RowScope.(Color) -> Unit) {
    val ground by animateColorAsState(if (on) Cream else Ink, tween(200), label = "chip")
    val edge by animateColorAsState(if (on) Cream else Line, tween(200), label = "chip-edge")
    val ink by animateColorAsState(if (on) Ink else Cream, tween(200), label = "chip-ink")
    Row(
        Modifier
            .height(IntrinsicSize.Min)
            .heightIn(min = 48.dp)
            .drawBehind {
                val inset = CHIP_INSET.toPx()
                val face = Size(size.width, size.height - 2 * inset)
                val corner = CornerRadius(9.dp.toPx())
                drawRoundRect(ground, Offset(0f, inset), face, corner)
                val stroke = 1.dp.toPx()
                drawRoundRect(edge, Offset(stroke / 2, inset + stroke / 2), Size(face.width - stroke, face.height - stroke), corner, Stroke(stroke))
            },
        verticalAlignment = Alignment.CenterVertically,
    ) { content(ink) }
}

/** A part of a [Chip] a finger presses, the whole height; its press shows on the face only. */
@Composable
private fun ChipPart(
    press: Modifier.(MutableInteractionSource) -> Modifier,
    start: Dp,
    end: Dp,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxHeight().press(source).padding(vertical = CHIP_INSET).clip(CHIP)
            .indication(source, LocalIndication.current).padding(start = start, end = end),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        content = content,
    )
}

@Composable
private fun ChipWords(text: String, ink: Color) {
    Text(text, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
}

/** A filter that is on or off: a tick before its word when on. TalkBack: `Unwatched, switch, on`. */
@Composable
private fun SwitchChip(label: String, on: Boolean, tag: String, change: (Boolean) -> Unit) {
    Chip(on) { ink ->
        ChipPart(
            { source -> toggleable(on, source, indication = null, role = Role.Switch, onValueChange = change) },
            start = 11.dp,
            end = 11.dp,
            modifier = Modifier.testTag("chip-$tag"),
        ) {
            if (on) Icon(Icons.Tick, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp).testTag("$tag-tick"))
            ChipWords(label, ink)
        }
    }
}

/**
 * A filter that is a list: [name] with a chevron, or once [chosen] the choice with a cross that
 * takes it away. A press on the words opens the list. TalkBack: `Genre, Comedy, drop-down list`,
 * then `Remove the genre`.
 */
@Composable
private fun ListChip(name: String, chosen: String?, tag: String, open: () -> Unit, remove: () -> Unit) {
    Chip(chosen != null) { ink ->
        ChipPart(
            { source -> clickable(source, indication = null, role = Role.DropdownList, onClick = open) },
            start = 11.dp,
            end = if (chosen != null) 2.dp else 9.dp,
            modifier = Modifier.semantics {
                contentDescription = name
                if (chosen != null) stateDescription = chosen
            }.testTag("chip-$tag"),
        ) {
            ChipWords(chosen ?: name, ink)
            if (chosen == null) Icon(Icons.Unfold, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp).testTag("$tag-chevron"))
        }
        if (chosen != null) {
            ChipPart(
                { source -> clickable(source, indication = null, role = Role.Button, onClick = remove) },
                start = 9.dp,
                end = 11.dp,
                modifier = Modifier.testTag("remove-$tag"),
            ) {
                Icon(Icons.Cross, contentDescription = "Remove the ${name.lowercase()}", tint = ink, modifier = Modifier.size(16.dp))
            }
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
        Pill("Clear", selected = false, Modifier.testTag("clear-filters"), onClick = clear)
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
            if (card != null) PosterCard(card, kinds = false) { open(card.page()) } else EmptyPoster()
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

/** The sheet of [tool]'s choices, the app's one sheet, the current one checked. */
@Composable
private fun LibrarySheet(tool: Tool?, model: LibraryModel, close: () -> Unit) {
    tool ?: return
    val title = when (tool) {
        Tool.Sort -> "Sort by"
        Tool.Genre -> "Genre"
        Tool.Decade -> "Decade"
    }
    Sheet(title, caption = null, tag = "sheet", onDismiss = close) {
        val ask = model.ask
        val choose: (LibraryAsk) -> Unit = { model.change(it); close() }
        when (tool) {
            Tool.Sort -> LibrarySort.entries.forEach { sort ->
                SheetLine(sort.label, null, "choice", chosen = ask.sort == sort) { choose(ask.copy(sort = sort)) }
            }
            Tool.Genre, Tool.Decade -> when (val choices = model.choices) {
                null, Load.Loading -> SheetLine("Loading…", null, "choices-loading")
                is Load.Failed -> Failure(choices) { model.loadChoices() }
                is Load.Ready -> if (tool == Tool.Genre) {
                    SheetLine("All genres", null, "choice", chosen = ask.genre == null) { choose(ask.copy(genre = null)) }
                    choices.value.genres.forEach { genre ->
                        SheetLine(genre, null, "choice", chosen = ask.genre == genre) { choose(ask.copy(genre = genre)) }
                    }
                } else {
                    SheetLine("All decades", null, "choice", chosen = ask.decade == null) { choose(ask.copy(decade = null)) }
                    choices.value.decades.forEach { year ->
                        SheetLine(decade(year), null, "choice", chosen = ask.decade == year) { choose(ask.copy(decade = year)) }
                    }
                }
            }
        }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(model: SearchModel, grid: LazyGridState, open: (Page) -> Unit, back: (() -> Unit)?, keyboard: Int = 0) {
    val focus = remember { FocusRequester() }
    val keys = LocalSoftwareKeyboardController.current
    // The words and where the cursor is; the words are the model's (Clear, a page made again).
    var field by remember { mutableStateOf(TextFieldValue(model.query, TextRange(model.query.length))) }
    if (field.text != model.query) field = TextFieldValue(model.query, TextRange(model.query.length))
    LaunchedEffect(Unit) { model.refreshElsewhere() }
    // The field keeps its input session while the keyboard is away: the keyboard, opening on it,
    // may put back its own idea of the field, the word being typed and the cursor at its end
    // (#317). Until it is up, a change that keeps the words keeps them selected; what the viewer
    // does (a letter, a touch on the field) ends it.
    var selecting by remember { mutableStateOf(false) }
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val density = LocalDensity.current
    // Each tap on Search in the bar (#300), shown or not: the field, the keyboard, the words
    // typed before selected. Not on the way back from a title, nor at a turn of the screen.
    LaunchedEffect(keyboard) {
        if (keyboard > model.keyboardAnswered) {
            model.keyboardAnswered = keyboard
            field = field.copy(selection = TextRange(0, field.text.length))
            selecting = true
            focus.requestFocus()
            keys?.show()
            withTimeoutOrNull(3_000) {
                snapshotFlow { ime.getBottom(density).let { it > 0 && it == imeTarget.getBottom(density) } }.first { it }
            }
            selecting = false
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
                    if (typed) selecting = false
                    field = if (selecting) it.copy(selection = TextRange(0, it.text.length), composition = null) else it
                    if (typed) model.type(it.text)
                },
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focus)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            selecting = false
                        }
                    }
                    .testTag("search-field"),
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
