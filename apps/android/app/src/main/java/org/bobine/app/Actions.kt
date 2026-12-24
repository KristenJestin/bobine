package org.bobine.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bobine.core.Card
import org.bobine.core.DownloadState
import org.bobine.core.Opens

/** One line of a sheet of actions: its icon, its words, and what it does. */
data class Action(val label: String, val icon: ImageVector, val tag: String, val run: () -> Unit)

/**
 * The sheet of actions a long press opens, over a poster or an episode: the title it acts on,
 * then one line per action. A line closes the sheet, then does what it says.
 */
@Composable
internal fun ActionSheet(title: String, caption: String?, actions: List<Action>, onDismiss: () -> Unit) {
    Sheet(title, caption, "actions", onDismiss) {
        // Each line keyed by its action, each key once (#333): a line that comes late (Watchlist,
        // #338) takes its own place and leaves the others as they are.
        keyedOnce(actions.map { it.tag }).zip(actions).forEach { (line, action) -> key(line) {
            Row(
                Modifier.fillMaxWidth().testTag(action.tag)
                    .clickable(role = Role.Button) {
                        onDismiss()
                        action.run()
                    }
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Icon(action.icon, contentDescription = null, tint = Cream, modifier = Modifier.size(22.dp))
                Text(action.label, color = Cream, fontSize = 15.sp)
            }
        } }
    }
}

/**
 * A sheet from the bottom, the look of every sheet of the app: its [title], [caption] under it,
 * then [content], which scrolls when it is long; a long one opens whole, so its last line is
 * reached by scrolling it. [tag] names it to the tests.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(title: String, caption: String?, tag: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = Raised, contentColor = Cream) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp).testTag(tag)) {
            Text(
                title,
                color = Cream,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            caption?.let { Text(it, color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp)) }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

/** A sheet's small heading: `Audio`, `Subtitles`. */
@Composable
internal fun SheetHeading(text: String) {
    Text(text, color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 2.dp))
}

/**
 * A line of a sheet: [start] on the left, [end] on the right, a check when [chosen]. With
 * [onClick], a thumb's height and a press on the whole.
 */
@Composable
internal fun SheetLine(start: String, end: String?, tag: String, chosen: Boolean = false, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().testTag(tag)
            .then(if (onClick != null) Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 24.dp, vertical = if (onClick != null) 12.dp else 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(start, color = Cream, fontSize = 15.sp, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
        end?.takeIf { it.isNotEmpty() }?.let { Text(it, color = Muted, fontSize = 13.sp, textAlign = TextAlign.End) }
        if (chosen) Icon(Icons.Check, contentDescription = "Chosen", tint = Cream, modifier = Modifier.size(18.dp))
    }
}

/**
 * A poster's actions (Home, grids, search): Open; Play or Resume and Play from the start, but for
 * a series' card, which has no one thing to play; Favorites and Watched, when its list says them; Add to a playlist, the
 * film, the series or the episode (#237).
 */
@Composable
internal fun PosterSheet(
    card: Card,
    marks: Marks,
    onOpen: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    /** On the watchlist's page (#338): Remove from Watchlist, with Undo there, in place of its button's line. */
    onRemoveFromWatchlist: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val play = LocalPlay.current
    val watched = card.watched?.let { marks.shown(card.key, Mark.Watched, it) }
    val inList = card.favourite?.let { marks.shown(card.key, Mark.MyList, it) }
    // A film's card plays the film, an episode's (keyed by the episode, opening its series) the episode.
    val playable = card.opens == Opens.Film || card.key != card.id
    val watchlist = onRemoveFromWatchlist?.let { Action("Remove from Watchlist", Icons.BookmarkOutline, "action-watchlist-remove", it) }
        ?: watchlistLine(card, marks)
    val actions = buildList {
        add(Action("Open", Icons.Forward, "action-open", onOpen))
        if (playable) addAll(playActions(resumes = marks.progress(card) != null) { play(PlayRequest(card.key, fromStart = it)) })
        inList?.let { now ->
            add(
                Action(favoriteAction(now), favoriteIcon(now), "action-my-list") {
                    marks.toggleListed(card.key, card.favourite == true)
                },
            )
        }
        watched?.let { now ->
            add(
                Action(if (now) "Mark as unwatched" else "Mark as watched", watchedIcon(now), "action-watched") {
                    marks.toggleWatched(card.key, card.watched == true)
                },
            )
        }
        onAddToPlaylist?.let { add(Action("Add to a playlist", Icons.Playlist, "action-playlist", it)) }
        // Last: it comes once the server said whether the watchlist holds the title, and moves no line.
        watchlist?.let(::add)
    }
    ActionSheet(card.title, card.caption, actions, onDismiss)
}

/**
 * The long press's Add to Watchlist or Remove from Watchlist (#338): the film or the series of
 * [card], once the server said whether the watchlist holds it; none with no watchlist chosen.
 */
@Composable
internal fun watchlistLine(card: Card, marks: Marks): Action? {
    val ask = LocalWatchlist.current ?: return null
    // There as the sheet opens, as last known; the server's word when it comes.
    val known = remember(card.id) { ask.known(card.id) }
    val held by produceState(known, card.id) { (ask.asked(card.id) as? Load.Ready)?.let { value = it.value } }
    val listed = held ?: return null
    val now = marks.shown(card.id, Mark.Watchlist, listed)
    // An episode's card stands for its series, whose watched mark it does not say.
    val watched = card.key == card.id && card.watched == true
    return Action(watchlistAction(now), watchlistIcon(now), "action-watchlist") { marks.toggleWatchlist(card.id, listed, watched) }
}

/**
 * What a long press offers to play: Play, or Resume for a title in progress, then Play from the
 * start beside it (#308). [play] is told whether it starts from the start.
 */
internal fun playActions(resumes: Boolean, play: (fromStart: Boolean) -> Unit): List<Action> = buildList {
    add(Action(if (resumes) "Resume" else "Play", Icons.Play, "action-play") { play(false) })
    if (resumes) add(Action("Play from the start", Icons.StartOver, "action-start-over") { play(true) })
}

/** What the long press offers for a favourite, [now] one or not (#294). */
internal fun favoriteAction(now: Boolean): String = if (now) "Remove from Favorites" else "Add to Favorites"

/** The mark of Favorite on a title's page: on, or not. */
internal fun favoriteIcon(on: Boolean): ImageVector = if (on) Icons.Heart else Icons.HeartOutline

/** The mark of Watchlist (#338): a bookmark, full when the title is in it. */
internal fun watchlistIcon(on: Boolean): ImageVector = if (on) Icons.Bookmark else Icons.BookmarkOutline

/** What the long press offers for the watchlist, the title [now] in it or not. */
internal fun watchlistAction(now: Boolean): String = if (now) "Remove from Watchlist" else "Add to Watchlist"

/** The mark of Watched: on, or not, as Favorite's heart, on a page and in a sheet. */
internal fun watchedIcon(on: Boolean): ImageVector = if (on) Icons.Check else Icons.CheckRing

/** Trailer's icon among a page's actions: never Play's, which plays the title itself (#294). */
internal val TRAILER_ICON: ImageVector get() = Icons.Clapperboard

/**
 * The mark of a download in [state] (none yet: null), but while it comes, a ring that fills: on the
 * phone, the arrow in a disc, never the check, which says watched (#294).
 */
internal fun downloadMark(state: DownloadState?): ImageVector = if (state == DownloadState.Done) Icons.Downloaded else Icons.Download

/**
 * An action of a title's page under Play: an icon over its name. [on], for one that is on or off
 * (Favorite, Watched), is said to the accessibility services as a switch, and drawn brighter on.
 */
@Composable
internal fun IconAction(label: String, icon: ImageVector, on: Boolean?, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val press = if (on == null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier.toggleable(value = on, role = Role.Switch, onValueChange = { onClick() })
    }
    val ink = if (on == false) Muted else Cream
    StackedAction(modifier.testTag(tag), press, mark = {
        Crossfade(icon, label = tag) { Icon(it, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp)) }
    }) {
        ActionLabel(label, ink)
    }
}

/**
 * Watchlist on a title's page (#338), before Favorite: a bookmark, full when the film or the
 * series [id] is in it ([listed], as the server said with the page); a press puts it in or takes
 * it out at once, and it comes back when the server refuses.
 */
@Composable
internal fun WatchlistAction(id: String, listed: Boolean, watched: Boolean, marks: Marks, modifier: Modifier) {
    val on = marks.shown(id, Mark.Watchlist, listed)
    IconAction("Watchlist", watchlistIcon(on), on, "watchlist-button", modifier) { marks.toggleWatchlist(id, listed, watched) }
}

/**
 * How an action under Play looks (#283): [mark] over [label], [press] on the whole, a thumb's
 * size at least; the Download button wears it too. No ground and no ring: Play is the page's one
 * filled button. The caller gives it its column of the line.
 */
@Composable
internal fun StackedAction(modifier: Modifier, press: Modifier, mark: @Composable () -> Unit, label: @Composable () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).then(press).heightIn(min = 58.dp).widthIn(min = 48.dp).padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
    ) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { mark() }
        label()
    }
}

/**
 * An action's name, on one line: with a large font it is drawn smaller rather than broken in a
 * word or cut, its column being a quarter of the phone. In an [ActionLine], at the line's size.
 */
@Composable
internal fun ActionLabel(text: String, ink: Color = Cream) {
    val style = TextStyle(color = ink, fontSize = LABEL, lineHeight = LINE_HEIGHT, textAlign = TextAlign.Center)
    val line = LocalActionLabels.current
    if (line == null) {
        BasicText(text, style = style, maxLines = 1, autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = LABEL, stepSize = 0.5.sp))
        return
    }
    // In a line: the size this name needs, told to the line, and the line's size drawn.
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth
        val own = remember(text, width, measurer) { fittedSize(measurer, text, style, width) }
        SideEffect { line.fitted(own) }
        val size = if (own < line.size) own else line.size
        // Wrapping on, as a lone label: it fits at this size, so it never breaks, and off, its
        // layout reads as overflowing its column.
        BasicText(text, style = style.copy(fontSize = size), maxLines = 1)
    }
}

/** The largest size, from [LABEL] down by half points to 6 sp, at which [text] holds in [width] pixels. */
private fun fittedSize(measurer: TextMeasurer, text: String, style: TextStyle, width: Int): TextUnit {
    if (width == Constraints.Infinity) return LABEL
    var size = LABEL.value
    // Measured as it is drawn, in its column: a word a fraction of a pixel too wide is cut.
    val column = Constraints(maxWidth = width)
    while (size > 6f && measurer.measure(text, style.copy(fontSize = size.sp), maxLines = 1, softWrap = false, constraints = column).hasVisualOverflow) size -= 0.5f
    return size.sp
}

/** An action's name at its largest. */
private val LABEL = 12.sp

/**
 * The names of one line of actions (#338): one size for all, the smallest any of them needs to
 * fit, so that no name stands out larger than the one beside it.
 */
@Stable
internal class ActionLabels {
    var size by mutableStateOf(LABEL)
        private set

    /** A name fits at [size]: the line takes it if it is smaller. */
    fun fitted(size: TextUnit) {
        if (size.isSp && size < this.size) this.size = size
    }
}

internal val LocalActionLabels = compositionLocalOf<ActionLabels?> { null }

/** A title's line of actions: its names at one size ([ActionLabels]). */
@Composable
internal fun ActionLine(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    val labels = remember { ActionLabels() }
    CompositionLocalProvider(LocalActionLabels provides labels) { Row(modifier, content = content) }
}

/** What the browser says at its bottom, a few seconds, when the server did not take a mark. */
@Composable
internal fun MarkFailure(marks: Marks, modifier: Modifier = Modifier) {
    val said = marks.said
    // The line stays written while it fades out.
    val last = remember { mutableStateOf("") }
    SideEffect { if (said != null) last.value = said.line }
    LaunchedEffect(said) {
        if (said != null) {
            delay(4_000)
            marks.dismiss(said)
        }
    }
    AnimatedVisibility(
        visible = said != null,
        modifier = modifier,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut(),
    ) {
        Text(
            said?.line ?: last.value,
            color = Cream,
            fontSize = 14.sp,
            modifier = Modifier.navigationBarsPadding().padding(16.dp).fillMaxWidth()
                .clip(RoundedCornerShape(10.dp)).background(Raised).border(1.dp, Line, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp).testTag("mark-failed"),
        )
    }
}
