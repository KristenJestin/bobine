package org.bobine.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The brand's ground and cream: the interface is monochrome, its accent near white. */
val Ink = Color(0xFF14120F)
val Cream = Color(0xFFECE5D8)
val Raised = Color(0xFF221F1A)
/** Secondary text, and the lines around panels and fields. */
val Muted = Cream.copy(alpha = 0.6f)
val Line = Cream.copy(alpha = 0.12f)

@Composable
fun BobineTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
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
        ),
        content = content,
    )
}
