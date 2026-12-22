package org.bobine.app

import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test
    fun the_time_left_says_when_the_film_ends() {
        assertEquals("−0:30:00 · ends at 21:43", timeLeft(3600.0, 5400.0, 1.0, LocalTime.of(21, 13)))
        // At twice the speed, the half hour left goes by in a quarter of an hour.
        assertEquals("−0:30:00 · ends at 21:28", timeLeft(3600.0, 5400.0, 2.0, LocalTime.of(21, 13)))
        assertEquals("−0:10:00 · ends at 00:05", timeLeft(0.0, 600.0, 1.0, LocalTime.of(23, 55)))
        assertNull(timeLeft(0.0, 0.0, 1.0, LocalTime.of(12, 0)))
    }
}
