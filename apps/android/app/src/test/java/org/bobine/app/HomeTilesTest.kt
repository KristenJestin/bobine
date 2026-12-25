package org.bobine.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.bobine.core.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Home's libraries as tiles, and its menu (#384): where the tiles' width and their scroll are
 * decided ([tileRow]), what the menu says of the account and of the downloads to come.
 */
class HomeTilesTest {
    /** A 360 dp phone less its margins of 16 dp. */
    private val room = 328.dp

    @Test
    fun four_tiles_share_360_dp_and_nothing_scrolls() {
        // Collections, the widest of the usual names, at the phone's font.
        val row = tileRow(room, 4, widest = 60.dp)
        assertEquals("four tiles do not share the room", 76.dp, row.width)
        assertFalse("four tiles at 360 dp scroll", row.scrolls)
    }

    @Test
    fun two_or_three_tiles_share_the_width() {
        assertEquals("two tiles do not share the room", TileRow(160.dp, scrolls = false), tileRow(room, 2, widest = 40.dp))
        assertEquals("three tiles do not share the room", TileRow(104.dp, scrolls = false), tileRow(room, 3, widest = 60.dp))
    }

    @Test
    fun seven_libraries_keep_a_readable_width_and_scroll() {
        val row = tileRow(room, 7, widest = 40.dp)
        assertEquals("seven tiles are squeezed under a readable width", 64.dp, row.width)
        assertTrue("seven tiles do not scroll", row.scrolls)
        // More than four never stretch to fill a wide screen.
        assertEquals("five tiles stretch over a wide screen", TileRow(64.dp, scrolls = false), tileRow(800.dp, 5, widest = 40.dp))
    }

    @Test
    fun the_largest_font_keeps_the_names_whole_and_scrolls() {
        // Collections at Android's largest font.
        val row = tileRow(room, 4, widest = 120.dp)
        assertTrue("a tile is narrower than its name: ${row.width}", row.width >= 120.dp)
        assertEquals("the tiles at the largest font do not take their name's width", 128.dp, row.width)
        assertTrue("four tiles at the largest font do not scroll", row.scrolls)
        assertEquals("two tiles at the largest font do not share the room", TileRow(160.dp, scrolls = false), tileRow(room, 2, widest = 120.dp))
    }

    @Test
    fun downloads_still_to_come_count_the_waiting_downloading_and_paused() {
        val rows = listOf(
            row("a", "Invented A", DownloadState.Queued),
            row("b", "Invented B", DownloadState.Downloading),
            row("c", "Invented C", DownloadState.Paused("Paused")),
            row("d", "Invented D", DownloadState.Done),
            row("e", "Invented E", DownloadState.Failed("The server refused.")),
        )
        assertEquals("the downloads still to come are not the waiting, downloading and paused ones", 3, toCome(rows))
        assertEquals("finished downloads count as to come", 0, toCome(rows.drop(3)))
    }

    @Test
    fun the_menu_shows_the_users_first_letter_in_capitals() {
        assertEquals("the user's first letter is not shown in capitals", "Z", initial("zoe"))
        assertEquals("É", initial("élodie"))
        assertNull("an empty name shows a letter", initial(""))
        assertNull("a blank name shows a letter", initial("  "))
    }

    @Test
    fun sign_out_reads_on_the_menu() {
        val ratio = contrast(SIGN_OUT_INK, Raised)
        assertTrue("Sign out reads at $ratio:1 on the menu's ground, under 4.5:1", ratio >= 4.5f)
    }

    /** The WCAG contrast of two colours. */
    private fun contrast(a: Color, b: Color): Float {
        val (light, dark) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (light + 0.05f) / (dark + 0.05f)
    }
}
