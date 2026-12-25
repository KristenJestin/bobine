package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import org.bobine.core.Card
import org.bobine.core.Opens
import org.bobine.core.SeerrCard
import org.bobine.core.SeerrKind
import org.bobine.core.WatchlistPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The watchlist's bookmark beside the favourite's heart (#358), as the app draws them on its
 * posters: a row at 360 dp of a poster with a heart, one with a bookmark, one with both and one
 * with none, kept as the screenshot `poster-marks`. A movie's and a series' mark (#385) on the
 * app's own posters at 360 dp, kept as `poster-kinds` and `poster-kinds-watching`.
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

    /** How many [mark]s are drawn inside what is tagged [inside]: a card merges what it holds. */
    private fun marks(mark: String, inside: String) =
        rule.onAllNodes(hasTestTag(mark) and hasAnyAncestor(hasTestTag(inside)), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun unmerged(tag: String): Rect = rule.onNode(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun inside(mark: String, poster: String): Rect =
        rule.onNode(hasTestTag(mark) and hasAnyAncestor(hasTestTag(poster)), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    /** A poster's picture: the top of its card, 2:3 ([PosterShape]). */
    private fun posterPicture(poster: String): Rect = unmerged(poster).let { Rect(it.left, it.top, it.right, it.top + it.width * 1.5f) }

    /** What a screen reader hears of a whole card, its words then its descriptions. */
    private fun said(card: String): Pair<List<String>, List<String>?> {
        val config = rule.onNode(hasTestTag(card)).fetchSemanticsNode().config
        return config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } to config.getOrNull(SemanticsProperties.ContentDescription)
    }

    private fun px(dp: Float) = dp * rule.density.density

    /** Draws [content] on the ground at 360 dp, and waits for the node tagged [last]. */
    private fun narrow(last: String, content: @Composable () -> Unit) {
        rule.runOnUiThread {
            rule.activity.setContent {
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(Modifier.width(NARROW.dp).align(Alignment.TopStart)) { content() }
                    }
                }
            }
        }
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(last), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        idle()
    }

    @Test
    fun a_movie_and_a_series_in_the_same_row_each_show_their_mark_discover_too_and_none_when_the_kind_is_not_known() {
        narrow("poster-waiting") {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(FILM, SERIES, EPISODE).forEach { card -> PosterCard(card, Modifier.weight(1f).testTag("poster-${card.key}")) {} }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SeerrPoster(SEERR_FILM, Modifier.weight(1f)) {}
                    SeerrPoster(SEERR_SERIES, Modifier.weight(1f)) {}
                    // A poster on its way (#323): no title yet, so no kind either.
                    PosterShape(Modifier.weight(1f).testTag("poster-waiting"), lines = { CardTitle(null); CardCaption(null) }) {}
                }
            }
        }

        assertEquals("the movie shows no film mark", 1, marks("kind-movie", "poster-${FILM.key}"))
        assertEquals("the movie shows a television mark", 0, marks("kind-series", "poster-${FILM.key}"))
        assertEquals("the series shows no television mark", 1, marks("kind-series", "poster-${SERIES.key}"))
        assertEquals("the series shows a film mark", 0, marks("kind-movie", "poster-${SERIES.key}"))
        assertEquals("an episode's poster does not show its series' mark", 1, marks("kind-series", "poster-${EPISODE.key}"))
        assertEquals("a movie of Discover shows no film mark", 1, marks("kind-movie", "seerr-${SEERR_FILM.tmdb}"))
        assertEquals("a series of Discover shows no television mark", 1, marks("kind-series", "seerr-${SEERR_SERIES.tmdb}"))
        assertEquals(
            "a poster whose kind is not known shows a mark",
            0,
            marks("kind-movie", "poster-waiting") + marks("kind-series", "poster-waiting"),
        )
        SystemClock.sleep(800)
        screenshot("poster-kinds")
    }

    @Test
    fun a_screen_reader_says_movie_or_tv_show_once_with_the_title() {
        narrow("poster-${EPISODE.key}") {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(FILM, SERIES, EPISODE).forEach { card -> PosterCard(card, Modifier.weight(1f).testTag("poster-${card.key}")) {} }
                SeerrPoster(SEERR_FILM, Modifier.weight(1f)) {}
            }
        }

        val (filmWords, film) = said("poster-${FILM.key}")
        assertTrue("the movie's card does not say its title: $filmWords", FILM.title in filmWords)
        assertEquals("the movie's card does not say `Movie` once: $film", listOf("Movie"), film)
        assertEquals("the series' card does not say `TV show` once", listOf("TV show"), said("poster-${SERIES.key}").second)
        assertEquals("an episode's card does not say `TV show` once", listOf("TV show"), said("poster-${EPISODE.key}").second)
        // Discover's caption says `Film` in words: the mark adds nothing to it.
        val (seerrWords, seerr) = said("seerr-${SEERR_FILM.tmdb}")
        assertTrue("Discover's card does not say its title: $seerrWords", SEERR_FILM.title in seerrWords)
        assertNull("Discover's card says its kind twice: $seerr", seerr)
    }

    @Test
    fun being_watched_the_mark_sits_above_the_progress_line_and_a_favourite_in_the_watchlist_keeps_its_four_marks_apart() {
        val core = rule.activity.core
        narrow("poster-${PLAIN.key}") {
            val scope = rememberCoroutineScope()
            val held = remember { Marks(core, scope).apply { heardWatchlist(0, WatchlistPage(listOf(EVERY_MARK), emptyList())) } }
            CompositionLocalProvider(LocalMarks provides held) {
                // Three a line, as the watchlist lays them: the app's narrowest posters.
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(EVERY_MARK, WATCHING, PLAIN).forEach { card -> PosterCard(card, Modifier.weight(1f).testTag("poster-${card.key}")) {} }
                }
            }
        }

        val all = "poster-${EVERY_MARK.key}"
        assertEquals("the movie being watched shows no film mark", 1, marks("kind-movie", all))
        assertEquals("the episode being watched shows no television mark", 1, marks("kind-series", "poster-${WATCHING.key}"))
        assertEquals("the movie shows no film mark", 1, marks("kind-movie", "poster-${PLAIN.key}"))
        assertEquals("the favourite shows no heart", 1, marks("heart", all))
        assertEquals("the title of the watchlist shows no bookmark", 1, marks("bookmark", all))
        assertEquals("the title being watched shows no progress line", 1, marks("poster-progress", all))

        val picture = posterPicture(all)
        assertTrue("the posters are not the narrowest: ${picture.width} px", picture.width <= px(108f))
        val plain = inside("kind-movie", "poster-${PLAIN.key}")
        val plainPicture = posterPicture("poster-${PLAIN.key}")
        assertNear(
            "the mark is not 22 dp, 6 dp from the picture's left and bottom",
            listOf(px(6f), px(6f), px(22f), px(22f)),
            listOf(plain.left - plainPicture.left, plainPicture.bottom - plain.bottom, plain.width, plain.height),
        )

        listOf(all to "kind-movie", "poster-${WATCHING.key}" to "kind-series").forEach { (poster, tag) ->
            val mark = inside(tag, poster)
            val progress = inside("poster-progress", poster)
            assertTrue("$poster: the mark is over the progress line: $mark, $progress", mark.bottom <= progress.top)
            assertEquals("$poster: the mark is not 4 dp above the progress line", px(4f), progress.top - mark.bottom, 0.5f)
            assertEquals("$poster: the mark left its corner's left", px(6f), mark.left - posterPicture(poster).left, 0.5f)
        }

        val drawn = listOf("heart", "bookmark", "poster-progress", "kind-movie").map { it to inside(it, all) }
        drawn.forEach { (tag, at) ->
            assertTrue("the $tag goes out of the picture: $at, $picture", at.left >= picture.left && at.right <= picture.right && at.top >= picture.top && at.bottom <= picture.bottom)
        }
        drawn.forEachIndexed { at, (tag, bounds) ->
            drawn.drop(at + 1).forEach { (other, its) -> assertTrue("the $tag is over the $other: $bounds, $its", !bounds.overlaps(its)) }
        }

        SystemClock.sleep(800)
        screenshot("poster-kinds-watching")
    }

    private companion object {
        const val NARROW = 360

        val FILM = Card("f1", Opens.Film, "f1", "The Invented Harbour", "1998", null, null)
        val SERIES = Card("s1", Opens.Series, "s1", "Invented Tides", "2021–2024", null, null)

        /** An episode's card: keyed by the episode, it opens its series. */
        val EPISODE = Card("e1", Opens.Series, "s1", "Invented Tides", "S2 · E1 · Low Water", null, null)
        val EVERY_MARK = Card("f2", Opens.Film, "f2", "Amber Invented", "2011", null, progress = 0.4f, favourite = true)
        val WATCHING = Card("e2", Opens.Series, "s2", "Glass Invented", "S1 · E4 · The Table", null, progress = 0.6f)
        val PLAIN = Card("f3", Opens.Film, "f3", "Copper Invented", "1987", null, null)
        val SEERR_FILM = SeerrCard(SeerrKind.Movie, 101, "Invented Lighthouse", "2003 · Film", null, "Pending", null)
        val SEERR_SERIES = SeerrCard(SeerrKind.Tv, 102, "Invented Coast", "2019 · Series", null, null, null)

        /** Plain pictures, a light one among them, so that the marks' ground shows on each. */
        val PICTURES = listOf(Color(0xFF34465A), Color(0xFF8A6E4B), Color(0xFFD8CFC0), Color(0xFF4B5E3C))
    }
}
