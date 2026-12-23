package org.bobine.app

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The quality a film of the server starts at (#244): the one kept for the network it starts on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QualityTest {
    private fun kept() = SharedPlayerPrefs(
        RuntimeEnvironment.getApplication().getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE),
    )

    @Test
    fun over_mobile_data_a_film_starts_at_8_mbps() {
        assertEquals(8_000_000L, startingQuality(kept(), metered = true))
    }

    @Test
    fun on_wifi_a_film_starts_as_its_file() {
        assertNull(startingQuality(kept(), metered = false))
    }

    @Test
    fun the_two_defaults_are_kept_apart() {
        kept().apply {
            wifiQuality = 20_000_000L
            mobileQuality = null
        }
        // Original over mobile data is a choice, kept: not the 8 Mb/s of a phone that never chose.
        assertEquals(20_000_000L, startingQuality(kept(), metered = false))
        assertNull(startingQuality(kept(), metered = true))
    }

    @Test
    fun a_quality_reads_as_the_core_says_it() {
        assertEquals("Original", qualityLabel(null))
        assertEquals("8 Mb/s", qualityLabel(8_000_000L))
        assertEquals("40 Mb/s", qualityLabel(40_000_000L))
    }
}
