package org.bobine.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.em

/** The brand's ground and cream: the interface is monochrome, its accent near white. */
val Ink = Color(0xFF14120F)
val Cream = Color(0xFFECE5D8)
val Raised = Color(0xFF221F1A)
/** Secondary text, and the lines around panels and fields. */
val Muted = Cream.copy(alpha = 0.6f)
val Line = Cream.copy(alpha = 0.12f)
/** The brand's red, as on the desktop: what plays (Play, Resume) and how far a title was watched, [Ink] on it. */
val Coral = Color(0xFFF45246)

/**
 * The lines' height, from each text's own size: Material's 24 sp, made for its 16 sp, set a
 * caption of 12 sp far under its title (#282). A text that sets its own keeps it. Given as the
 * texts' style, not Material's typography, whose text fields mix its sizes with the ones in sp.
 */
val LINE_HEIGHT = 1.35.em

/** Material's colours: its primary stays cream, as the switches and the fields it paints. */
internal val BobineColors = darkColorScheme(
    primary = Cream,
    onPrimary = Ink,
    secondary = Cream,
    onSecondary = Ink,
    background = Ink,
    onBackground = Cream,
    surface = Raised,
    onSurface = Cream,
    surfaceContainer = Raised,
    onSurfaceVariant = Cream.copy(alpha = 0.7f),
)

@Composable
fun BobineTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = BobineColors) {
        ProvideTextStyle(LocalTextStyle.current.copy(lineHeight = LINE_HEIGHT), content)
    }
}
