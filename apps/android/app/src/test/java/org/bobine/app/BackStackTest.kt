package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BackStackTest {
    @Test
    fun two_quick_backs_never_leave_the_home() {
        val pages = BackStack("home")
        pages.push("film")
        // The leaving page still takes a tap while it slides away.
        pages.back()
        pages.back()
        assertEquals(listOf("home"), pages.entries)
    }
}
