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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.bobine.core.Card
import org.bobine.core.Opens

/** One line of a sheet of actions: its icon, its words, and what it does. */
data class Action(val label: String, val icon: ImageVector, val tag: String, val run: () -> Unit)

/**
 * The sheet of actions a long press opens, over a poster or an episode: the title it acts on,
 * then one line per action. A line closes the sheet, then does what it says.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionSheet(title: String, caption: String?, actions: List<Action>, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Raised, contentColor = Cream) {
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("actions")) {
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
            actions.forEach { action ->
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
            }
        }
    }
}

/**
 * A poster's actions (Home, grids, search): Open; Play or Resume, but for a series' card, which
 * has no one thing to play; My list and Watched, when its list says them; Add to a playlist, the
 * film, the series or the episode (#237).
 */
@Composable
internal fun PosterSheet(card: Card, marks: Marks, onOpen: () -> Unit, onAddToPlaylist: (() -> Unit)? = null, onDismiss: () -> Unit) {
    val play = LocalPlay.current
    val watched = card.watched?.let { marks.shown(card.key, Mark.Watched, it) }
    val inList = card.favourite?.let { marks.shown(card.key, Mark.MyList, it) }
    // A film's card plays the film, an episode's (keyed by the episode, opening its series) the episode.
    val playable = card.opens == Opens.Film || card.key != card.id
    val actions = buildList {
        add(Action("Open", Icons.Forward, "action-open", onOpen))
        if (playable) {
            val resumes = card.progress != null && watched != true
            add(Action(if (resumes) "Resume" else "Play", Icons.Play, "action-play") { play(PlayRequest(card.key)) })
        }
        inList?.let { now ->
            add(
                Action(if (now) "Remove from My list" else "Add to My list", if (now) Icons.Check else Icons.Plus, "action-my-list") {
                    marks.toggleListed(card.key, card.favourite == true)
                },
            )
        }
        watched?.let { now ->
            add(
                Action(if (now) "Mark as unwatched" else "Mark as watched", if (now) Icons.CheckRing else Icons.Check, "action-watched") {
                    marks.toggleWatched(card.key, card.watched == true)
                },
            )
        }
        onAddToPlaylist?.let { add(Action("Add to a playlist", Icons.Playlist, "action-playlist", it)) }
    }
    ActionSheet(card.title, card.caption, actions, onDismiss)
}

/**
 * An action of a title's page beside Play: an icon in a ring, its name under it. [on], for one
 * that is on or off (My list, Watched), is said to the accessibility services as a switch.
 */
@Composable
internal fun IconAction(label: String, icon: ImageVector, on: Boolean?, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val press = if (on == null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier.toggleable(value = on, role = Role.Switch, onValueChange = { onClick() })
    }
    StackedAction(modifier.testTag(tag), press, mark = {
        Crossfade(icon, label = tag) { Icon(it, contentDescription = null, tint = Cream, modifier = Modifier.size(22.dp)) }
    }) {
        Text(label, color = Cream, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

/**
 * How an action beside Play looks: [mark] in a ring, [label] under it, [press] on the whole; the
 * Download button wears it too. No ground of its own: Play is the page's one filled button.
 */
@Composable
internal fun StackedAction(modifier: Modifier, press: Modifier, mark: @Composable () -> Unit, label: @Composable () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).then(press).widthIn(min = 64.dp).padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(40.dp).border(1.dp, Line, CircleShape), contentAlignment = Alignment.Center) { mark() }
        label()
    }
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
