package org.bobine.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The bottom bar (#238): the app's places, a filled icon and its name under it each, the current
 * one in full ink, the others muted; the change eases as the desktop's bar does. No pill, no
 * Material colours: the app's ground with a line above it. It keeps clear of the navigation bar
 * and, in landscape, of a camera's cutout. Its names grow with the phone's font up to [BAR_FONT_SCALE],
 * as the system's own bars do, so that the four fit a narrow phone.
 */
@Composable
internal fun PlacesBar(places: List<Place>, current: Place, onTap: (Place) -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Ink).testTag("places")
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Line))
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(BAR_FONT_SCALE))) {
            Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                places.forEach { place ->
                    PlaceItem(place, place == current, Modifier.weight(1f)) { onTap(place) }
                }
            }
        }
    }
}

@Composable
private fun PlaceItem(place: Place, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val ink by animateColorAsState(if (selected) Cream else Muted, tween(220), label = "place-ink")
    val size by animateFloatAsState(if (selected) 1f else 0.92f, tween(220), label = "place-size")
    Column(
        modifier.heightIn(min = 52.dp).testTag("place-${place.name.lowercase()}")
            .selectable(
                selected = selected,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            // No side padding: at the largest font a name takes the item's whole width.
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(place.icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp).scale(size))
        Text(
            place.label,
            color = ink,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** The largest the bar's names grow with the phone's font. */
internal const val BAR_FONT_SCALE = 1.3f

private val Place.icon: ImageVector
    get() = when (this) {
        Place.Home -> Icons.Home
        Place.Search -> Icons.Search
        Place.Lists -> Icons.Bookmark
        Place.Downloads -> Icons.Download
    }
