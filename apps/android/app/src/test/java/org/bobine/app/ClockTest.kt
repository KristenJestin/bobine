package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockTest {
    @Test
    fun the_clock_shows_hours_minutes_seconds() {
        assertEquals("1:12:04", clock(4324.7))
        assertEquals("0:00:59", clock(59.9))
        assertEquals("0:12:00", clock(720.0))
        assertEquals("10:00:00", clock(36000.0))
        assertEquals("0:00:00", clock(-3.0))
        assertEquals("0:00:00", clock(Double.NaN))
    }
}
