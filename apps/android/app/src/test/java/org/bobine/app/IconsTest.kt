package org.bobine.app

import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.sp
import org.bobine.core.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun the_names_of_a_line_of_actions_take_the_smallest_size_any_needs() {
        val line = ActionLabels()
        assertEquals(12.sp, line.size)
        line.fitted(9.5.sp)
        line.fitted(11.sp)
        assertEquals("a name larger than the smallest set the line's size", 9.5.sp, line.size)
    }

    @Test
    fun the_watchlists_bookmark_is_hollow_when_the_title_is_out() {
        // The middle of the bookmark, and its rim at the left.
        assertTrue("in the watchlist, the bookmark is not full", filledAt(Icons.Bookmark, 12f, 10f))
        assertFalse("out of the watchlist, the bookmark is full", filledAt(Icons.BookmarkOutline, 12f, 10f))
        assertTrue("out of the watchlist, the bookmark has no rim", filledAt(Icons.BookmarkOutline, 5.5f, 10f))
    }

    /**
     * Whether [icon] paints the point ([x], [y]): a path paints it when a ray from it to the right
     * crosses its outlines an odd number of times (each path filled even-odd, as [Icons] draws them;
     * an arc counted as the line to its end, which is enough for a point away from the corners).
     */
    private fun filledAt(icon: ImageVector, x: Float, y: Float): Boolean {
        fun paths(group: VectorGroup): List<VectorPath> = group.flatMap { node ->
            when (node) {
                is VectorPath -> listOf(node)
                is VectorGroup -> paths(node)
                else -> emptyList()
            }
        }
        return paths(icon.root).any { path ->
            assertEquals(PathFillType.EvenOdd, path.pathFillType)
            var crossings = 0
            var cx = 0f
            var cy = 0f
            var sx = 0f
            var sy = 0f
            fun to(nx: Float, ny: Float) {
                if ((cy > y) != (ny > y) && x < cx + (y - cy) * (nx - cx) / (ny - cy)) crossings++
                cx = nx
                cy = ny
            }
            for (node in path.pathData) {
                when (node) {
                    is PathNode.MoveTo -> { to(sx, sy); cx = node.x; cy = node.y; sx = cx; sy = cy }
                    is PathNode.RelativeMoveTo -> { to(sx, sy); cx += node.dx; cy += node.dy; sx = cx; sy = cy }
                    is PathNode.LineTo -> to(node.x, node.y)
                    is PathNode.RelativeLineTo -> to(cx + node.dx, cy + node.dy)
                    is PathNode.HorizontalTo -> to(node.x, cy)
                    is PathNode.RelativeHorizontalTo -> to(cx + node.dx, cy)
                    is PathNode.VerticalTo -> to(cx, node.y)
                    is PathNode.RelativeVerticalTo -> to(cx, cy + node.dy)
                    is PathNode.ArcTo -> to(node.arcStartX, node.arcStartY)
                    is PathNode.RelativeArcTo -> to(cx + node.arcStartDx, cy + node.arcStartDy)
                    is PathNode.Close -> to(sx, sy)
                    else -> error("a node this test does not read: $node")
                }
            }
            to(sx, sy)
            crossings % 2 == 1
        }
    }
}
