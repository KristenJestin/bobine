package org.bobine.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/** How tall a row of Edit Home is: what a drag must cross to pass the next one. */
private val SLOT_HEIGHT = 52.dp

/**
 * Edit Home (#284): each row of the Home with a handle to move it and a switch to hide it. A row
 * dragged by its handle passes the next one once it has crossed half of it; TalkBack offers Move
 * up and Move down instead. Every change shows at once on the Home and is kept.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditHomeSheet(model: HomeModel, onDismiss: () -> Unit) {
    // Open whole: half way, the last rows start out of sight and a drag competes with the sheet's.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Raised,
        contentColor = Cream,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 26.dp)
                .testTag("edit-home-sheet"),
        ) {
            Text("Edit Home", color = Cream, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
            val step = with(LocalDensity.current) { SLOT_HEIGHT.toPx() }
            var dragging by remember { mutableStateOf<String?>(null) }
            var offset by remember { mutableFloatStateOf(0f) }
            val slots = model.slots
            slots.forEachIndexed { at, slot ->
                key(slot.key) {
                    val dragged = dragging == slot.key
                    SlotLine(
                        slot,
                        first = at == 0,
                        last = at == slots.lastIndex,
                        model,
                        Modifier.zIndex(if (dragged) 1f else 0f).offset { IntOffset(0, if (dragged) offset.roundToInt() else 0) }
                            .alpha(if (dragged) 0.85f else 1f),
                        handle = Modifier.pointerInput(slot.key) {
                            detectVerticalDragGestures(
                                onDragStart = { dragging = slot.key; offset = 0f },
                                onDragEnd = { dragging = null; offset = 0f },
                                onDragCancel = { dragging = null; offset = 0f },
                            ) { change, amount ->
                                change.consume()
                                offset += amount
                                val now = model.slots.indexOfFirst { it.key == slot.key }
                                if (offset > step / 2 && now < model.slots.lastIndex) {
                                    model.move(slot.key, now + 1)
                                    offset -= step
                                } else if (offset < -step / 2 && now > 0) {
                                    model.move(slot.key, now - 1)
                                    offset += step
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

/** A row of Edit Home: its handle and its heading (Move up and Move down for TalkBack), its switch. */
@Composable
private fun SlotLine(slot: Slot, first: Boolean, last: Boolean, model: HomeModel, modifier: Modifier, handle: Modifier) {
    Row(modifier.fillMaxWidth().height(SLOT_HEIGHT).background(Raised), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).semantics(mergeDescendants = true) {
                customActions = buildList {
                    if (!first) add(CustomAccessibilityAction("Move up") { model.moveBy(slot.key, -1); true })
                    if (!last) add(CustomAccessibilityAction("Move down") { model.moveBy(slot.key, 1); true })
                }
            }.testTag("slot-${slot.key}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(handle.padding(vertical = 12.dp, horizontal = 4.dp).testTag("grip-${slot.key}")) {
                Icon(Icons.Grip, contentDescription = null, tint = Muted, modifier = Modifier.size(22.dp))
            }
            Text(slot.label, color = Cream, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2)
        }
        Box(
            Modifier.toggleable(value = slot.shown, role = Role.Switch) { model.show(slot.key, it) }
                .semantics { contentDescription = "Show ${slot.label}" }
                .padding(8.dp).testTag("show-${slot.key}"),
        ) { Switch(slot.shown) }
    }
}
