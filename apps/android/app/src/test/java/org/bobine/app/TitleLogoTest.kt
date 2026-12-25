package org.bobine.app

import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

/** A title's logo on its page (#373): the size it is drawn at. */
class TitleLogoTest {
    /** At 3 pixels a dp: 280 dp wide, as on the Home, and 88 dp high at most. */
    private val room = Size(840f, 264f)

    private fun assertSize(what: String, expected: Size, actual: Size) {
        assertEquals("$what: the width, in $actual", expected.width, actual.width, 0.5f)
        assertEquals("$what: the height, in $actual", expected.height, actual.height, 0.5f)
    }

    @Test
    fun a_logo_fits_its_width_and_height_never_distorted() {
        assertSize("a wide logo is not held by its width", Size(840f, 105f), logoFit(2000, 250, room))
        assertSize("a tall logo is not held by 88 dp", Size(264f, 264f), logoFit(800, 800, room))
        assertSize("a logo wider and taller than the room is distorted", Size(528f, 264f), logoFit(1200, 600, room))
        assertSize("a small logo is not as large as on the Home", Size(840f, 224f), logoFit(300, 80, room))
    }
}
