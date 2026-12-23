package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The film's and the series' pages, tidier (#258), in the real app over the real Rust core and a
 * fake server inside the test (the browsing test's invented titles): the series' main button,
 * started and all watched; the rating and the season's actions on a narrow phone with the largest
 * font; a long season opened for its next episode; a film with one version and with two. A
 * screenshot of each.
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
    private fun narrowWithTheLargestFont() {
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                            CompositionLocalProvider(LocalDensity provides Density(density.density, LARGEST_FONT)) {
                                // With the phone's downloads, as the real start: Download shows.
                                App(rule.activity.core, Phone.downloads(rule.activity))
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
        assertTrue("the series' page never showed", waitForTag("series") && waitFor("Season 2"))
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
            assertTrue("the main button is not first in the actions: $play, $list", play.left < list.left && play.top < list.bottom)
            assertFalse("the old line of the next episode is still there", rule.onAllNodes(hasTestTag("next")).fetchSemanticsNodes().isNotEmpty())
            SystemClock.sleep(600)
            screenshot("started")
            rule.onNodeWithTag("play").performClick()
            assertTrue("the main button does not play the episode", waitFor("From the start"))
            screenshot("started-resume")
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
    fun the_rating_goes_under_the_facts_on_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            narrowWithTheLargestFont()
            tap("The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("PG-13"))
            assertTrue("the rating is not tagged", waitForTag("rating") && waitForTag("facts"))
            SystemClock.sleep(800)
            screenshot("narrow-film")
            val facts = bounds("facts")
            val rating = bounds("rating")
            assertTrue("the rating is beside the facts, not under them: $rating, $facts", rating.top >= facts.bottom - 0.5f)
            val width = with(rule.density) { NARROW.dp.toPx() }
            assertTrue("the rating is cut: $rating in $width", rating.right <= width + 0.5f)
        }
    }

    @Test
    fun the_seasons_actions_are_one_line_of_icons_on_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            narrowWithTheLargestFont()
            openTidewaterFromItsLibrary()
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasTestTag("season-watched")) }
            assertTrue("the season has no Watched", waitForTag("season-watched"))
            assertTrue("the season has no Download", waitForTag("download-season"))
            SystemClock.sleep(800)
            screenshot("narrow-seasons")
            val watched = bounds("season-watched")
            val download = bounds("download-season")
            val width = with(rule.density) { NARROW.dp.toPx() }
            assertTrue("the season's actions are not on one line: $watched, $download", watched.top < download.bottom && download.top < watched.bottom)
            assertTrue("a season's action is cut: $watched, $download in $width", watched.left >= 0f && download.right <= width + 0.5f)
            assertFalse("the season's actions still have their long names", shown("Mark season as watched") || shown("Download season"))
        }
    }

    @Test
    fun a_long_season_opened_for_its_next_episode_scrolls_to_it() {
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
            // Scrolled to the tenth episode, the seasons' line may be out of the list.
            assertTrue("the series' page never showed", waitForTag("series"))
            val there = waitUntil(10_000) {
                rule.onAllNodes(hasText("10. ${TIDES[9]}")).fetchSemanticsNodes().any { node ->
                    val root = rule.onNodeWithTag("series").fetchSemanticsNode().boundsInRoot
                    node.boundsInRoot.top >= root.top && node.boundsInRoot.bottom <= root.bottom
                }
            }
            SystemClock.sleep(800)
            screenshot("long-season")
            assertTrue("the page did not scroll to the episode to watch", there)
        }
    }

    @Test
    fun a_film_with_one_version_says_it_in_one_line_and_unfolds_it() {
        val one = film(
            HARBOUR, "The Quiet Harbour", 1998,
            ""","CommunityRating":7.4,"OfficialRating":"PG-13","Overview":"A lighthouse keeper finds a boat with no crew.","Genres":["Drama"],""" +
                """"MediaSources":[{"Id":"5a000000000000000000000000000002","Name":"The Quiet Harbour - 1080p","Container":"mkv","MediaStreams":[""" +
                """{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080},""" +
                """{"Type":"Audio","Index":1,"Codec":"aac","Language":"eng","Channels":6},""" +
                """{"Type":"Subtitle","Index":2,"Codec":"subrip","Language":"eng"},""" +
                """{"Type":"Subtitle","Index":3,"Codec":"subrip","Language":"fre"}]}]""",
        )
        FakeServer(ROUTES + mapOf("/Items/$HARBOUR" to one), token = TOKEN).use { server ->
            signIn(server)
            openFromTheLibrary("Films", "The Quiet Harbour")
            assertTrue("one version is not said in one line", waitForTag("version-line"))
            runCatching { rule.onNodeWithTag("version-line").performScrollTo() }
            assertTrue("the line does not say the version, its audio and its subtitles", shown("1080p · English · AAC 5.1 · 2 subtitles"))
            assertFalse("the tracks are listed before the line is tapped", shown("Subtitles"))
            SystemClock.sleep(600)
            screenshot("one-version")
            rule.onNodeWithTag("version-line").performClick()
            assertTrue("a tap does not unfold the tracks", waitFor("Subtitles"))
            runCatching { rule.onNodeWithTag("film").performScrollToNode(hasText("Subtitles")) }
            SystemClock.sleep(600)
            screenshot("one-version-unfolded")
        }
    }

    @Test
    fun a_film_with_two_versions_keeps_its_pills_and_tracks() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openFromTheLibrary("Films", "The Quiet Harbour")
            assertTrue("the film's page shows no version", waitFor("4K HDR10") && waitFor("1080p"))
            assertTrue("two versions say no audio track", shown("English · TrueHD 7.1"))
            assertFalse("two versions are said in one line", rule.onAllNodes(hasTestTag("version-line")).fetchSemanticsNodes().isNotEmpty())
            runCatching { rule.onNodeWithTag("film").performScrollToNode(hasText("Audio")) }
            SystemClock.sleep(600)
            screenshot("two-versions")
        }
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val LOW_WATER_ID = "e0000000000000000000000000000021"
        const val LOW_WATER_SOURCE = "5a000000000000000000000000000211"

        /** A long season's invented titles. */
        val TIDES = listOf(
            "Low Water", "Bell Tower", "Neap", "Spring Tide", "Ebb", "Flood", "Slack",
            "Undertow", "Riptide", "Tenth Tide", "Storm Surge", "High Water",
        )
    }
}
