package org.bobine.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real app and the real Rust core browse a fake Jellyfin server inside the test: signed in,
 * the Home shows its rows, a library its posters, then a film's page, a series' page, and the
 * search finds a title. A screenshot at each step. Every image is asked by the core with the token
 * in a header: no request line carries it.
 */
class BrowseOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [text], and says whether it came: the assertion that follows says what is missing. */
    private fun waitFor(text: String, timeoutMs: Long = 20_000): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { shown(text) } }
        return shown(text)
    }

    /** Scrolls the lazy list tagged [list] until [text] is composed, and says whether it is. */
    private fun scrolledTo(list: String, text: String): Boolean {
        runCatching { rule.onNodeWithTag(list).performScrollToNode(hasText(text, substring = true)) }
        idle()
        return shown(text)
    }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    /** How many [mark]s are drawn inside what is tagged [inside] (#385): a card merges what it holds. */
    private fun marks(mark: String, inside: String) =
        rule.onAllNodes(hasTestTag(mark) and hasAnyAncestor(hasTestTag(inside)), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    @Test
    fun browsing_walks_from_the_home_to_a_library_a_film_a_series_and_the_search() {
        // The film the server streams: the test APK's, as the player's tests play it.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val served = File(instrumentation.targetContext.cacheDir, "harbour.mkv")
        instrumentation.context.assets.open("film-4x3-h264.mkv").use { from -> served.outputStream().use { from.copyTo(it) } }
        FakeServer(ROUTES, files = mapOf("/Videos/$HARBOUR/stream" to served), token = TOKEN).use { server ->
            rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()

            val home = waitFor("Continue watching")
            screenshot("home")
            assertTrue("the Home shows no Continue watching", home)
            // The rows below the screen are composed once scrolled to (the emulator is in landscape).
            // Continue watching says what is left of an episode in progress (#284).
            assertTrue("the Home shows no episode of Tidewater", scrolledTo("home", "S2 · E1 · 40m left"))
            assertTrue("the Home shows no Next up", scrolledTo("home", "Next up"))
            assertTrue("the Home shows no Recently added", scrolledTo("home", "Recently added in Films"))
            // A row of one library still says each poster's kind (#385): the Home's rows look the same.
            assertEquals("a film of the Home's rows shows no film mark", 1, marks("kind-movie", "poster-$AMBER"))
            assertTrue("the Home shows no Recently added in Series", scrolledTo("home", "Recently added in Series"))
            assertEquals("a series of the Home's rows shows no television mark", 1, marks("kind-series", "poster-$TIDEWATER"))
            val rows = screenshot("home-rows")
            runCatching { rule.onNodeWithTag("home").performScrollToIndex(0) }

            if (home) tap("Films")
            val library = waitFor("Copper Sky")
            val grid = screenshotAfter("library", rows)
            assertTrue("the library shows no poster", library && shown("Amber Fields"))
            // A library's page holds one kind: its posters say none (#385).
            assertEquals("a library's page marks its posters' kind", 0, marks("kind-movie", "grid") + marks("kind-series", "grid"))

            if (library) tap("The Quiet Harbour")
            val film = waitFor("4K HDR10")
            val filmShot = screenshotAfter("film", grid)
            assertTrue("the film's page shows no version", film)
            // Its tracks in one line, their sheet a tap away (#283).
            assertTrue("the film's page shows no audio track", shown("2 audio tracks"))
            assertTrue("the film's page shows no cast", shown("Tomas Brell"))

            // Started elsewhere at 0:20:00, Start over plays it from its start at once (#308), over
            // the page, which is still there, as it was, once the player is closed.
            runCatching { rule.onNodeWithTag("start-over").performScrollTo().performClick() }
            val homeAsked = server.requests.count { it.startsWith("GET /UserItems/Resume") }
            waitForSubtitle(SubtitleInk.Yellow, "film-playing")
            // The film's page was asked once, and the player asked the film again to play it.
            val asked = server.requests.count { it.startsWith("GET /Items/$HARBOUR?") }
            runCatching { rule.waitUntil(20_000) { server.reports.any { it.first == "/Sessions/Playing" } } }
            assertTrue("the server was not told the film plays", server.reports.any { it.first == "/Sessions/Playing" })
            assertFalse("Start over asked where to start", shown("From the start"))
            val begun = server.reports.first { it.first == "/Sessions/Playing" }.second
            // Sent once the film is loaded, a few seconds in: inside its 20 seconds, far from 0:20:00.
            val at = Regex("\"PositionTicks\":\\s*(\\d+)").find(begun)?.groupValues?.get(1)?.toLong() ?: -1
            assertTrue("Start over did not play from the start: $begun", at in 0 until 200_000_000)
            back()
            val again = waitFor("4K HDR10")
            screenshot("film-after-playing")
            assertTrue("closing the player did not come back to the film's page", again)
            // The player hid the bars; closed, they are back, light on the dark ground.
            var bars = false
            var light = true
            val look = {
                rule.runOnUiThread {
                    val window = rule.activity.window
                    bars = ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
                    light = WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars
                }
            }
            runCatching { rule.waitUntil(5_000) { look(); bars } }
            assertTrue("the status bar is not given back once the player closes", bars)
            assertFalse("the status bar's icons are dark again after the player", light)
            runCatching { rule.waitUntil(10_000) { server.reports.any { it.first == "/Sessions/Playing/Stopped" } } }
            assertTrue("the server was not told the film stopped", server.reports.any { it.first == "/Sessions/Playing/Stopped" })
            // The page stayed, and is asked again for what the player changed (its progress).
            runCatching { rule.waitUntil(10_000) { server.requests.count { it.startsWith("GET /Items/$HARBOUR?") } > asked } }
            assertTrue(
                "the film's page was not asked again after the player",
                server.requests.count { it.startsWith("GET /Items/$HARBOUR?") } > asked,
            )

            back()
            back()
            val onHome = waitFor("Continue watching")
            // Back on the Home, it is asked again: the film's new progress shows.
            runCatching { rule.waitUntil(10_000) { server.requests.count { it.startsWith("GET /UserItems/Resume") } > homeAsked } }
            assertTrue(
                "the Home is not asked again after a film was played from it",
                server.requests.count { it.startsWith("GET /UserItems/Resume") } > homeAsked,
            )
            if (onHome) tap("Tidewater")
            waitFor("Tidewater")
            val series = scrolledTo("series", "Season 2")
            val seriesShot = screenshotAfter("series", filmShot)
            // The season shown is one pill; the others are in its list (#283).
            runCatching { rule.onNodeWithTag("season-pill").performClick() }
            assertTrue("the series' page shows no season", series && waitFor("Season 1"))
            runCatching { rule.onAllNodes(hasText("Season 2") and hasAnyAncestor(hasTestTag("seasons-sheet"))).onFirst().performClick() }
            assertTrue("the series' page shows no episode", scrolledTo("series", "Bell Tower"))
            val episodes = screenshotAfter("series-episodes", seriesShot)

            back()
            if (waitFor("Continue watching")) rule.onNodeWithTag("place-search").performClick()
            runCatching { rule.onNodeWithTag("search-field").performTextInput("harb") }
            val found = waitFor("Harbour Lights")
            screenshotAfter("search", episodes)
            assertTrue("the search finds nothing", found)
            assertTrue("the search's series shows no television mark", marks("kind-series", "grid") >= 1)
            assertTrue("the search's film shows no film mark", marks("kind-movie", "grid") >= 1)

            val lines = server.requests.toList()
            assertTrue("no image was asked", lines.any { it.contains("/Images/") })
            assertFalse("a request line carries the token", lines.any { it.contains(TOKEN) })
            assertFalse("an image is asked with the token in its address", lines.any { it.contains("api_key", true) || it.contains("ApiKey", true) })
        }
    }

    @Test
    fun a_version_is_chosen_in_the_apps_sheet() {
        val bell = "e0000000000000000000000000000022"
        val sources = ""","MediaSources":[""" +
            """{"Id":"$BELL_4K","Name":"Bell Tower - 2160p","Container":"mkv","MediaStreams":[{"Type":"Video","Index":0,"Codec":"hevc","Width":3840,"Height":2160}]},""" +
            """{"Id":"$BELL_1080","Name":"Bell Tower - 1080p","Container":"mkv","MediaStreams":[{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080}]}]"""
        val twoVersions = BELL_TOWER.removeSuffix("}") + sources + "}"
        val routes = ROUTES + mapOf(
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(LOW_WATER, twoVersions),
            "/Items/$bell" to twoVersions,
            "/Items/$bell/PlaybackInfo" to """{"MediaSources":[{"Id":"$BELL_1080","Name":"Bell Tower - 1080p","Container":"mkv","MediaStreams":[]}],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
        )
        FakeServer(routes, token = TOKEN).use { server ->
            rule.waitUntil(20_000) { rule.onAllNodes(hasTestTag("address")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            if (waitFor("Continue watching")) tap("Tidewater")
            waitFor("Tidewater")
            assertTrue("the series' page shows no Bell Tower", scrolledTo("series", "Bell Tower"))
            tap("2. Bell Tower")

            val offered = waitFor("Which version?", 10_000)
            screenshot("episode-versions")
            assertTrue("an episode with two versions plays without offering the choice", offered)
            assertTrue("the choice does not name both versions", shown("4K") && shown("1080p"))
            // The app's sheet (#309): a line per version, the sheet's width and a thumb high.
            val sheet = rule.onNodeWithTag("episode-versions").fetchSemanticsNode().boundsInRoot
            val lines = rule.onAllNodes(hasTestTag("episode-version")).fetchSemanticsNodes().map { it.boundsInRoot }
            val thumb = with(rule.density) { 48.dp.toPx() }
            assertTrue("not a line per version: $lines", lines.size == 2)
            assertTrue("the versions are not the sheet's lines: $lines in $sheet", lines.all { it.width >= sheet.width - 1f && it.height >= thumb - 0.5f })
            assertTrue(
                "the versions do not scroll, the last ones cut in landscape",
                rule.onAllNodes(hasTestTag("episode-versions") and hasScrollAction()).fetchSemanticsNodes().isNotEmpty(),
            )
            tap("1080p")
            val asked = runCatching {
                rule.waitUntil(20_000) { server.requests.toList().any { it.contains("/Videos/$bell/stream") && it.contains("mediaSourceId=$BELL_1080") } }
            }.isSuccess
            assertTrue("the version chosen is not the one played: ${server.requests.toList().filter { it.contains("/Videos/") }}", asked)
        }
    }

    companion object {
        const val BELL_4K = "5a000000000000000000000000000221"
        const val BELL_1080 = "5a000000000000000000000000000222"
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"

        const val FILMS = "11111111111111111111111111111111"
        const val SERIES_LIBRARY = "22222222222222222222222222222222"
        const val HARBOUR = "f0000000000000000000000000000001"
        const val AMBER = "f0000000000000000000000000000002"
        const val COPPER = "f0000000000000000000000000000003"
        const val TIDEWATER = "50000000000000000000000000000001"
        const val ORCHARD = "50000000000000000000000000000002"
        const val LIGHTS = "50000000000000000000000000000003"
        const val SEASON_1 = "5e000000000000000000000000000001"
        const val SEASON_2 = "5e000000000000000000000000000002"

        /** A poster of [hue]: a gradient, no text, enough for a screenshot to show where it is. */
        fun png(hue: Float, width: Int = 300, height: Int = 450): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val top = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.55f))
            val bottom = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.5f, 0.15f))
            Canvas(bitmap).drawRect(
                0f, 0f, width.toFloat(), height.toFloat(),
                Paint().apply { shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, bottom, Shader.TileMode.CLAMP) },
            )
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        fun film(id: String, name: String, year: Int, extra: String = "") =
            """{"Id":"$id","Name":"$name","Type":"Movie","ProductionYear":$year,"RunTimeTicks":66000000000,"ImageTags":{"Primary":"p-$id"},"BackdropImageTags":["b-$id"]$extra}"""

        fun series(id: String, name: String, year: Int) =
            """{"Id":"$id","Name":"$name","Type":"Series","ProductionYear":$year,"ImageTags":{"Primary":"p-$id"},"BackdropImageTags":["b-$id"]}"""

        fun episode(id: String, name: String, season: String, s: Int, n: Int, series: String, seriesName: String, position: Long = 0) =
            """{"Id":"$id","Name":"$name","Type":"Episode","IndexNumber":$n,"ParentIndexNumber":$s,"SeasonId":"$season","SeriesId":"$series","SeriesName":"$seriesName","SeriesPrimaryImageTag":"p-$series","RunTimeTicks":31200000000,"UserData":{"PlaybackPositionTicks":$position,"Played":false},"ImageTags":{"Primary":"p-$id"}}"""

        fun items(vararg items: String) = """{"Items":[${items.joinToString(",")}],"TotalRecordCount":${items.size}}"""

        val LOW_WATER = episode("e0000000000000000000000000000021", "Low Water", SEASON_2, 2, 1, TIDEWATER, "Tidewater", 7_200_000_000)
        val BELL_TOWER = episode("e0000000000000000000000000000022", "Bell Tower", SEASON_2, 2, 2, TIDEWATER, "Tidewater")
        val FIRST_LIGHT = episode("e0000000000000000000000000000011", "First Light", SEASON_1, 1, 1, TIDEWATER, "Tidewater")
        val LONG_TABLE = episode("e0000000000000000000000000000031", "The Long Table", "5e000000000000000000000000000003", 1, 4, ORCHARD, "Glass Orchard")

        val HARBOUR_DETAIL = film(
            HARBOUR, "The Quiet Harbour", 1998,
            ""","CommunityRating":7.4,"OfficialRating":"PG-13","Overview":"A lighthouse keeper finds a boat with no crew.","Genres":["Drama","Mystery"],""" +
                """"UserData":{"PlaybackPositionTicks":12000000000,"Played":false},""" +
                """"People":[{"Name":"Ines Varga","Id":"90000000000000000000000000000001","Type":"Director"},{"Name":"Tomas Brell","Id":"90000000000000000000000000000002","Role":"Keeper","Type":"Actor"}],""" +
                """"MediaSources":[""" +
                """{"Id":"5a000000000000000000000000000001","Name":"The Quiet Harbour - 2160p","Container":"mkv","MediaStreams":[""" +
                """{"Type":"Video","Index":0,"Codec":"hevc","Width":3840,"Height":2160,"VideoRangeType":"HDR10"},""" +
                """{"Type":"Audio","Index":1,"Codec":"truehd","Language":"eng","Channels":8},""" +
                """{"Type":"Audio","Index":2,"Codec":"ac3","Language":"fre","Channels":6},""" +
                """{"Type":"Subtitle","Index":3,"Codec":"subrip","Language":"eng"}]},""" +
                """{"Id":"5a000000000000000000000000000002","Name":"The Quiet Harbour - 1080p","Container":"mkv","MediaStreams":[""" +
                """{"Type":"Video","Index":0,"Codec":"h264","Width":1920,"Height":1080},""" +
                """{"Type":"Audio","Index":1,"Codec":"aac","Language":"eng","Channels":2}]}]""",
        )

        val TIDEWATER_DETAIL =
            """{"Id":"$TIDEWATER","Name":"Tidewater","Type":"Series","ProductionYear":2021,"EndDate":"2024-05-12T00:00:00.0000000Z","CommunityRating":8.1,"OfficialRating":"TV-14","Overview":"A fishing town and its tides.","Genres":["Drama"],"ImageTags":{"Primary":"p-$TIDEWATER"},"BackdropImageTags":["b-$TIDEWATER"],"People":[]}"""

        /** What Jellyfin answers, invented; every item's poster and backdrop. */
        val ROUTES: Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/Sessions/Logout" to "",
            "/UserViews" to items(
                """{"Name":"Films","Id":"$FILMS","CollectionType":"movies","Type":"CollectionFolder"}""",
                """{"Name":"Series","Id":"$SERIES_LIBRARY","CollectionType":"tvshows","Type":"CollectionFolder"}""",
            ),
            "/UserItems/Resume" to items(
                film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"PlaybackPositionTicks":12000000000,"Played":false}"""),
                LOW_WATER,
            ),
            "/Shows/NextUp" to items(LOW_WATER, LONG_TABLE),
            "/Shows/NextUp?SeriesId=$TIDEWATER" to items(LOW_WATER),
            "/Items/Latest?ParentId=$FILMS" to "[${film(HARBOUR, "The Quiet Harbour", 1998)},${film(AMBER, "Amber Fields", 2011)},${film(COPPER, "Copper Sky", 1987)}]",
            "/Items/Latest?ParentId=$SERIES_LIBRARY" to "[${series(TIDEWATER, "Tidewater", 2021)},${series(ORCHARD, "Glass Orchard", 2023)}]",
            "/Items?ParentId=$FILMS" to items(film(AMBER, "Amber Fields", 2011), film(COPPER, "Copper Sky", 1987), film(HARBOUR, "The Quiet Harbour", 1998)),
            "/Items?ParentId=$SERIES_LIBRARY" to items(series(ORCHARD, "Glass Orchard", 2023), series(TIDEWATER, "Tidewater", 2021)),
            "/Items?SearchTerm=*&IncludeItemTypes=Movie" to items(film(HARBOUR, "The Quiet Harbour", 1998)),
            "/Items?SearchTerm=*&IncludeItemTypes=Series" to items(series(LIGHTS, "Harbour Lights", 2016)),
            "/Persons" to items(),
            "/Items/$HARBOUR" to HARBOUR_DETAIL,
            "/Items/$HARBOUR/Similar" to items(),
            "/Items/$HARBOUR/PlaybackInfo" to """{"MediaSources":[{"Id":"5a000000000000000000000000000001","Name":"The Quiet Harbour - 2160p","Container":"mkv","MediaStreams":[]}],"PlaySessionId":"9c0ffee09c0ffee09c0ffee09c0ffee0"}""",
            "/Sessions/Playing" to "",
            "/Sessions/Playing/Progress" to "",
            "/Sessions/Playing/Stopped" to "",
            "/Items/$TIDEWATER" to TIDEWATER_DETAIL,
            "/Items/$TIDEWATER/Similar" to items(),
            "/Shows/$TIDEWATER/Seasons" to items(
                """{"Id":"$SEASON_1","Name":"Season 1","Type":"Season","IndexNumber":1}""",
                """{"Id":"$SEASON_2","Name":"Season 2","Type":"Season","IndexNumber":2}""",
            ),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_1" to items(FIRST_LIGHT),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(LOW_WATER, BELL_TOWER),
        ) + listOf(HARBOUR, AMBER, COPPER, TIDEWATER, ORCHARD, LIGHTS).flatMapIndexed { at, id ->
            listOf(
                "/Items/$id/Images/Primary" to png(at * 50f),
                "/Items/$id/Images/Backdrop" to png(at * 50f, 720, 405),
            )
        } + listOf(LOW_WATER, BELL_TOWER, FIRST_LIGHT).mapIndexed { at, json ->
            "/Items/${json.substringAfter("\"Id\":\"").substringBefore('"')}/Images/Primary" to png(200f + at * 30f, 480, 270)
        }
    }
}
