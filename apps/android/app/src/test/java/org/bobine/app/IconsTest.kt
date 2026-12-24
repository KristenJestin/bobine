package org.bobine.app

import org.bobine.core.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Each action of a title's page wears its own icon (#294): the check means watched, or chosen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IconsTest {
    @Test
    fun no_two_actions_of_a_page_share_an_icon_whatever_their_state() {
        val states = listOf(true, false)
        for (favourite in states) for (watched in states) for (download in listOf(null, DownloadState.Done)) for (listed in states) {
            val page = mapOf(
                "Play" to Icons.Play,
                // The watchlist's bookmark (#338).
                "Watchlist" to watchlistIcon(listed),
                "Favorite" to favoriteIcon(favourite),
                "Watched" to watchedIcon(watched),
                "Start over" to Icons.StartOver,
                "Trailer" to TRAILER_ICON,
                "Download" to downloadMark(download),
            )
            val shared = page.entries.groupBy({ it.value }, { it.key }).values.filter { it.size > 1 }
            assertTrue("favourite $favourite, watched $watched, download $download, in the watchlist $listed: $shared share an icon", shared.isEmpty())
        }
        assertNotEquals("Trailer wears Play's icon", Icons.Play, TRAILER_ICON)
        assertEquals(Icons.Clapperboard, TRAILER_ICON)
        assertEquals("the heart does not tell a favourite", Icons.Heart, favoriteIcon(true))
        assertEquals(Icons.HeartOutline, favoriteIcon(false))
        assertEquals("watched is not the check in its disc", Icons.Check, watchedIcon(true))
        assertEquals("not watched is not the check in its ring", Icons.CheckRing, watchedIcon(false))
    }

    @Test
    fun a_title_on_the_phone_shows_the_arrow_in_a_disc_never_the_check() {
        // The same mark on a film's page, a series' episode line and the Downloads page.
        val done = downloadMark(DownloadState.Done)
        assertEquals("a title on the phone does not show the arrow in a disc", Icons.Downloaded, done)
        assertNotEquals("a title on the phone shows the check", Icons.Check, done)
        assertNotEquals(Icons.CheckRing, done)
        assertEquals("a title not on the phone does not show the download arrow", Icons.Download, downloadMark(null))
        assertEquals(Icons.Download, downloadMark(DownloadState.Paused("Paused")))
        assertEquals(Icons.Download, downloadMark(DownloadState.Failed("Failed")))
    }
}
