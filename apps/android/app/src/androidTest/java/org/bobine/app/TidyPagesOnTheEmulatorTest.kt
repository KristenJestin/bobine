package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FIRST_LIGHT
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.BELL_TOWER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_1
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_2
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.episode
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The film's and the series' pages, tidier (#258), in the real app over the real Rust core and a
 * fake server inside the test (the browsing test's invented titles): the series' main button,
 * started and all watched; the rating and the season's actions on a narrow phone with the largest
 * font; a long season opened for its next episode stays at its top (#333); the episodes to come
 * under the season, late without moving it, whole with the largest font (#355). A screenshot of each.
 * A film's versions and tracks are [TitlePagesOnTheEmulatorTest]'s (#283).
 */
class TidyPagesOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun bounds(tag: String): Rect = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** The app again, on a phone [NARROW] wide with Android's largest font. */
    private fun narrowWithTheLargestFont() = narrow(largestFont = true)

    /** The app again, on a phone [NARROW] wide, with Android's largest font or the phone's own. */
    private fun narrow(largestFont: Boolean) {
        // A start of its own each time: a second one would keep the page the first left open.
        val start = Any()
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                key(start) {
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDensity provides Density(density.density, if (largestFont) LARGEST_FONT else density.fontScale)) {
                                    // With the phone's downloads, as the real start: Download shows.
                                    App(rule.activity.core, Phone.downloads(rule.activity))
                                }
                            }
                        }
                    }
                }
            }
        }
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** A poster of the library [library] (`Films`, `Series`), tapped in its grid. */
    private fun openFromTheLibrary(library: String, title: String) {
        tap(library)
        assertTrue("the library $library never showed", waitUntil { rule.onAllNodes(hasText(title) and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().isNotEmpty() })
        rule.onAllNodes(hasText(title) and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
    }

    /** The series' page, from its poster in the Series library: it opens at its top. */
    private fun openTidewaterFromItsLibrary() {
        openFromTheLibrary("Series", "Tidewater")
        // One pill names the season shown (#283): the one of the episode to watch.
        assertTrue("the series' page never showed", waitForTag("series") && waitForTag("season-pill"))
    }

    @Test
    fun a_series_started_offers_to_resume_its_episode_first_in_its_actions() {
        val source = """{"Id":"$LOW_WATER_SOURCE","Name":"Low Water - 1080p","Container":"mkv","MediaStreams":[{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080}]}"""
        val routes = ROUTES + mapOf(
            "/Items/$LOW_WATER_ID" to LOW_WATER.removeSuffix("}") + ""","MediaSources":[$source]}""",
            "/Items/$LOW_WATER_ID/PlaybackInfo" to """{"MediaSources":[$source],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            openTidewaterFromItsLibrary()
            assertTrue("the series' page has no main button", waitForTag("play"))
            assertTrue("the main button does not say Resume S2 · E1", shown("Resume S2 · E1"))
            assertTrue(
                "the episode's title is not under the main button",
                rule.onAllNodes(hasText("Low Water") and hasAnyAncestor(hasTestTag("play")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
            val play = bounds("play")
            val list = bounds("my-list")
            // The main button first, the width of the page, the other actions under it (#283).
            assertTrue("the main button is not above the actions: $play, $list", play.bottom <= list.top + 0.5f)
            assertFalse("the old line of the next episode is still there", rule.onAllNodes(hasTestTag("next")).fetchSemanticsNodes().isNotEmpty())
            SystemClock.sleep(600)
            screenshot("started")
            // Resume resumes (#308): the player asks the server for the episode's stream at once.
            rule.onNodeWithTag("play").performClick()
            assertTrue(
                "the main button does not play the episode",
                waitUntil(30_000) { server.requests.toList().any { it.contains(" /Videos/$LOW_WATER_ID/stream") } },
            )
            assertFalse("the main button asked where to start", shown("From the start"))
        }
    }

    @Test
    fun a_series_all_watched_offers_to_play_its_first_episode_again() {
        val watched = { json: String -> json.replace("\"Played\":false", "\"Played\":true").replace("\"PlaybackPositionTicks\":7200000000", "\"PlaybackPositionTicks\":0") }
        val routes = ROUTES + mapOf(
            "/Shows/NextUp?SeriesId=$TIDEWATER" to items(),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_1" to items(watched(FIRST_LIGHT)),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(watched(LOW_WATER), watched(BELL_TOWER)),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            openTidewaterFromItsLibrary()
            assertTrue("a series all watched has no main button", waitForTag("play"))
            assertTrue("the main button does not say Play again S1 · E1", waitFor("Play again S1 · E1"))
            assertTrue(
                "the first episode's title is not under the main button",
                rule.onAllNodes(hasText("First Light") and hasAnyAncestor(hasTestTag("play")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
            SystemClock.sleep(600)
            screenshot("all-watched")
        }
    }

    @Test
    fun the_facts_and_the_rating_are_whole_on_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            narrowWithTheLargestFont()
            tap("The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("PG-13"))
            // The rating ends the facts' line (#283), which wraps rather than cuts.
            assertTrue("the facts do not end with the rating", waitUntil { rule.onAllNodes(hasTestTag("facts") and hasText("★\u00A07.4", substring = true)).fetchSemanticsNodes().isNotEmpty() })
            SystemClock.sleep(800)
            screenshot("narrow-film")
            // The star and its number wrap together, never apart.
            val layout = mutableListOf<TextLayoutResult>()
            rule.onNodeWithTag("facts").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            val star = layout.first().layoutInput.text.indexOf('★')
            assertEquals("the rating's star is apart from its number", layout.first().getLineForOffset(star), layout.first().getLineForOffset(star + 4))
            val facts = bounds("facts")
            val width = with(rule.density) { NARROW.dp.toPx() }
            assertTrue("the facts are cut: $facts in $width", facts.left >= 0f && facts.right <= width + 0.5f)
        }
    }

    @Test
    fun the_seasons_line_is_whole_on_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            narrowWithTheLargestFont()
            openTidewaterFromItsLibrary()
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("season-watched")) }
            // The season's pill and Mark all watched (#283): at its right, or under it, never cut.
            assertTrue("the season has no Mark all watched", waitForTag("season-watched"))
            assertTrue("the season is not one pill", waitForTag("season-pill"))
            SystemClock.sleep(800)
            screenshot("narrow-seasons")
            val watched = bounds("season-watched")
            val pill = bounds("season-pill")
            val width = with(rule.density) { NARROW.dp.toPx() }
            assertTrue("the season's line is cut: $pill, $watched in $width", pill.left >= 0f && watched.left >= 0f && pill.right <= width + 0.5f && watched.right <= width + 0.5f)
            assertFalse("the season's actions still have their long names", shown("Mark season as watched") || shown("Download season"))
        }
    }

    @Test
    fun a_long_season_opened_for_its_next_episode_stays_at_its_top_on_its_season() {
        val season = (1..12).map { n ->
            episode("e00000000000000000000000000002${"%02d".format(n)}", TIDES[n - 1], SEASON_2, 2, n, TIDEWATER, "Tidewater")
        }
        val tenth = season[9]
        val routes = ROUTES + mapOf(
            "/UserItems/Resume" to items(film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"PlaybackPositionTicks":12000000000,"Played":false}""")),
            "/Shows/NextUp" to items(tenth),
            "/Shows/NextUp?SeriesId=$TIDEWATER" to items(tenth),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(*season.toTypedArray()),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasText("S2 · E10 · ${TIDES[9]}")) }
            assertTrue("the Home has no Next up", waitFor("S2 · E10 · ${TIDES[9]}"))
            tap("S2 · E10 · ${TIDES[9]}")
            assertTrue("the series' page never showed", waitForTag("series"))
            assertTrue("the season's episodes never came", waitFor("1. ${TIDES[0]}"))
            // Longer than the page took to scroll to the episode, before #333.
            SystemClock.sleep(2_000)
            idle()
            screenshot("long-season")
            val root = rule.onNodeWithTag("series").fetchSemanticsNode().boundsInRoot
            val play = rule.onAllNodes(hasTestTag("play")).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
            assertTrue("the page left its top: Play at $play in $root", play != null && play.top >= root.top)
            assertTrue("the page is not on the episode's season", shown("Season 2"))
        }
    }

    @Test
    fun the_episodes_to_come_show_under_the_season_late_without_moving_it_and_whole_with_the_largest_font() {
        val today = LocalDate.now()
        // Two episodes to come of the season shown, the last on the server, and the next season's first.
        val upcoming = items(
            toCome("e0000000000000000000000000000023", "Neap", 2, 3, today.plusDays(1)),
            toCome("e0000000000000000000000000000024", "Spring Tide", 2, 4, today.plusDays(3)),
            toCome("e0000000000000000000000000000031", "High Water", 3, 1, today.plusDays(40)),
        )
        // The answer comes once the page has shown its episodes.
        val late = CountDownLatch(1)
        val routes = ROUTES + mapOf("/Shows/Upcoming?ParentId=$TIDEWATER" to { late.await(30, TimeUnit.SECONDS); upcoming })
        // The days are the core's words, tested apart: here only what each line names.
        val said = listOf("Episode 3, Neap, ", "Episode 4, Spring Tide, ", "Season 3, ")
        val heard = said.map { hasContentDescription(it, substring = true) }.reduce { one, other -> one or other }
        val lines = { rule.onAllNodes(hasAnyAncestor(hasTestTag("upcoming")) and heard).fetchSemanticsNodes() }
        FakeServer(routes, token = TOKEN).use { server ->
            try {
                signIn(server)
                narrow(largestFont = false)
                openTidewaterFromItsLibrary()
                assertTrue("the season's episodes never came", waitFor("2. Bell Tower"))
                runCatching { rule.onNodeWithTag("series").performScrollToNode(hasText("2. Bell Tower", substring = true)) }
                idle()
                val pill = bounds("season-pill")
                val last = rule.onAllNodes(hasTestTag("episode")).fetchSemanticsNodes().last().boundsInRoot
                assertFalse("the episodes to come showed before their answer", rule.onAllNodes(hasTestTag("upcoming")).fetchSemanticsNodes().isNotEmpty())
                late.countDown()
                assertTrue("the episodes to come never showed", waitForTag("upcoming"))
                idle()
                assertEquals("the season moved as the episodes to come came", pill, bounds("season-pill"))
                assertEquals("the last episode moved as the episodes to come came", last, rule.onAllNodes(hasTestTag("episode")).fetchSemanticsNodes().last().boundsInRoot)
                runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("upcoming")) }
                assertTrue("the season does not list its two episodes to come and the next season's date: ${lines().size}", waitUntil { lines().size == 3 })
                assertTrue("the part has no heading", shown("Upcoming"))
                SystemClock.sleep(800)
                screenshot("upcoming")

                narrowWithTheLargestFont()
                openTidewaterFromItsLibrary()
                // Under the fold with this font: the page draws them only once it is scrolled to them.
                assertTrue(
                    "the episodes to come never showed with the largest font",
                    waitUntil { runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("upcoming")) }.isSuccess },
                )
                assertTrue("a line is missing with the largest font: ${lines().size}", waitUntil { lines().size == 3 })
                SystemClock.sleep(800)
                screenshot("upcoming-large")
                val width = with(rule.density) { NARROW.dp.toPx() }
                val part = bounds("upcoming")
                assertTrue("the part is cut: $part in $width", part.left >= 0f && part.right <= width + 0.5f)
                lines().forEach { line ->
                    val box = line.boundsInRoot
                    assertTrue("a line is cut: $box in $width", box.left >= 0f && box.right <= width + 0.5f && box.height > 0f)
                }
            } finally {
                late.countDown()
            }
        }
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val LOW_WATER_ID = "e0000000000000000000000000000021"
        const val LOW_WATER_SOURCE = "5a000000000000000000000000000211"

        /** An episode to come as `/Shows/Upcoming` lists it: an entry without a file, dated. */
        fun toCome(id: String, name: String, season: Int, number: Int, day: LocalDate) =
            """{"Id":"$id","Name":"$name","Type":"Episode","SeriesId":"$TIDEWATER","SeriesName":"Tidewater","ParentIndexNumber":$season,"IndexNumber":$number,"PremiereDate":"${day}T00:00:00.0000000Z","LocationType":"Virtual"}"""

        /** A long season's invented titles. */
        val TIDES = listOf(
            "Low Water", "Bell Tower", "Neap", "Spring Tide", "Ebb", "Flood", "Slack",
            "Undertow", "Riptide", "Tenth Tide", "Storm Surge", "High Water",
        )
    }
}
