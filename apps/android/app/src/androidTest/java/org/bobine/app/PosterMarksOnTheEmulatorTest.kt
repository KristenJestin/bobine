package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watchlist's bookmark beside the favourite's heart (#358), as the app draws them on its
 * posters: a row at 360 dp of a poster with a heart, one with a bookmark, one with both and one
 * with none, kept as the screenshot `poster-marks`.
 */
class PosterMarksOnTheEmulatorTest : EmulatorTest() {
    private fun bounds(tag: String, poster: String): Rect =
        rule.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("picture-$poster")), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun picture(poster: String): Rect = rule.onNode(hasTestTag("picture-$poster"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** Where [tag] sits from its poster's top right corner, and how big it is. */
    private fun fromCorner(tag: String, poster: String): List<Float> {
        val mark = bounds(tag, poster)
        val picture = picture(poster)
        return listOf(picture.right - mark.right, mark.top - picture.top, mark.width, mark.height)
    }

    /** [actual] is [expected] to half a pixel each: two posters may fall on different fractions of a pixel. */
    private fun assertNear(message: String, expected: List<Float>, actual: List<Float>) {
        assertTrue("$message: $actual, not $expected", expected.zip(actual).all { (a, b) -> kotlin.math.abs(a - b) <= 0.5f })
    }

    private fun count(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun the_bookmark_has_the_hearts_place_and_size_and_both_sit_side_by_side_at_360_dp() {
        val posters = listOf(
            Triple("heart", true, false),
            Triple("bookmark", false, true),
            Triple("both", true, true),
            Triple("none", false, false),
        )
        rule.runOnUiThread {
            rule.activity.setContent {
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Row(
                            Modifier.width(NARROW.dp).padding(16.dp).align(Alignment.TopStart),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            posters.forEachIndexed { at, (name, heart, bookmark) ->
                                PosterShape(
                                    Modifier.weight(1f),
                                    picture = Modifier.testTag("picture-$name"),
                                    lines = {
                                        CardTitle("Invented Film ${at + 1}")
                                        CardCaption(name)
                                    },
                                ) {
                                    Box(Modifier.fillMaxSize().background(PICTURES[at]))
                                    PictureMarks(heart = heart, bookmark = bookmark, Modifier.align(Alignment.TopEnd))
                                }
                            }
                        }
                    }
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("picture-none"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        idle()

        assertEquals("not a heart on the poster with a heart and the one with both", 2, count("heart"))
        assertEquals("not a bookmark on the poster with a bookmark and the one with both", 2, count("bookmark"))
        assertEquals(
            "a bookmark is not said `In your watchlist`",
            2,
            rule.onAllNodes(hasContentDescription("In your watchlist"), useUnmergedTree = true).fetchSemanticsNodes().size,
        )
        assertNear("the bookmark alone is not where the heart is, nor its size", fromCorner("heart", "heart"), fromCorner("bookmark", "bookmark"))
        assertNear("with the bookmark, the heart left its corner", fromCorner("heart", "heart"), fromCorner("heart", "both"))
        val bookmark = bounds("bookmark", "both")
        val heart = bounds("heart", "both")
        assertTrue("the bookmark is not at the heart's left: $bookmark, $heart", bookmark.right <= heart.left)
        assertEquals("the bookmark is not on the heart's line", heart.top, bookmark.top, 0.5f)
        assertEquals("the bookmark is not the heart's size", heart.width, bookmark.width, 0.5f)

        // Found in the semantics tree, the row may not be drawn yet.
        SystemClock.sleep(800)
        screenshot("poster-marks")
    }

    private companion object {
        const val NARROW = 360

        /** Plain pictures, a light one among them, so that the marks' ground shows on each. */
        val PICTURES = listOf(Color(0xFF34465A), Color(0xFF8A6E4B), Color(0xFFD8CFC0), Color(0xFF4B5E3C))
    }
}
