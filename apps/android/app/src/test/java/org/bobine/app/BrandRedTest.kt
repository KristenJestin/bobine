package org.bobine.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What plays is in the brand's red, as on the desktop (#376); the rest stays cream. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrandRedTest {
    /** WCAG's contrast ratio, as the desktop's theme computes it. */
    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun hex(color: Color) = "#%08X".format(color.toArgb())

    @Test
    fun play_and_resume_are_red_everywhere_they_are_a_filled_button() {
        assertEquals("the red of what plays is not the brand's", "#FFF45246", hex(Coral))
    }

    @Test
    fun the_text_on_the_red_reads() {
        val ratio = contrast(Ink, Coral)
        assertTrue("Ink on ${hex(Coral)}: contrast $ratio, under 4.5", ratio >= 4.5f)
    }

    @Test
    fun no_other_control_changes_colour() {
        assertEquals("Material's primary, the switches' and the fields', is no longer cream", hex(Cream), hex(BobineColors.primary))
        assertEquals("Material's secondary is no longer cream", hex(Cream), hex(BobineColors.secondary))
        assertEquals("the cream changed", "#FFECE5D8", hex(Cream))
    }
}
