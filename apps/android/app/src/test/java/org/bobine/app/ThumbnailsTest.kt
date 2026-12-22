package org.bobine.app

import org.bobine.core.Cell
import org.bobine.core.Thumbnails
import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailsTest {
    /** Jellyfin's usual cut: 660 thumbnails, 10 by 10 to a tile, one every ten seconds; 7 tiles. */
    private val thumbnails = Thumbnails(width = 320, height = 180, columns = 10, rows = 10, count = 660, interval = 10.0)

    @Test
    fun the_thumbnail_of_a_moment_is_its_place_in_its_tile() {
        assertEquals(Cell(tile = 0, column = 0, row = 0), thumbnails.cellAt(0.0))
        assertEquals(Cell(tile = 0, column = 5, row = 1), thumbnails.cellAt(155.0))
        assertEquals(Cell(tile = 4, column = 2, row = 3), thumbnails.cellAt(4329.0))
        // The last one past the end, the first before the start.
        assertEquals(Cell(tile = 6, column = 9, row = 5), thumbnails.cellAt(1e9))
        assertEquals(Cell(tile = 0, column = 0, row = 0), thumbnails.cellAt(-5.0))
    }
}
