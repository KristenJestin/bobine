package org.bobine.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import org.bobine.core.RustCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Seerr on the phone (#246), in the real app over the real Rust core: a fake Jellyfin server and a
 * fake Seerr server inside the test, TMDb's pictures served by the latter (no test reaches the
 * internet). Nothing of Seerr shows until its address and key are saved; then the Home's pills open
 * Discover, a title's page asks for a film, a series asks by season, and the search ends with what
 * the server does not hold. A screenshot of each page.
 */
class SeerrOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    /** The text of the field tagged [tag], as the screen holds it. */
    private fun fieldText(tag: String): String =
        rule.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun signIn(server: FakeServer) {
        waitFor("no sign-in", 30_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        waitFor("the Home never showed", 30_000) { tagged("home") }
    }

    @Test
    fun seerr_set_up_in_the_settings_discovers_and_requests_titles() {
        val requests = AtomicInteger()
        FakeServer(JELLYFIN, token = TOKEN).use { jellyfin ->
            FakeServer(seerrRoutes(requests)).use { seerr ->
                (rule.activity.core as? RustCore)?.seerrPicturesFrom(seerr.address)
                signIn(jellyfin)
                SystemClock.sleep(1_000)
                assertFalse("Discover shows before Seerr is set up", tagged("discover"))

                // The Settings' Integrations: the address and the key, saved and tested at once.
                rule.onNodeWithTag("menu").performClick()
                waitFor("the Home's menu has no Settings", 5_000) { tagged("settings-menu") }
                rule.onNodeWithTag("settings-menu").performClick()
                waitFor("the Settings did not open", 10_000) { tagged("settings-page") }
                rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("seerr-test"))
                rule.onNodeWithTag("seerr-address").performTextInput(seerr.address)
                rule.onNodeWithTag("seerr-key").performTextInput(KEY)
                rule.onNodeWithTag("seerr-save").performScrollTo()
                rule.onNodeWithTag("seerr-save").performClick()
                waitFor("Seerr is not said connected", 20_000) { shown("Connected to Seerr 2.7.3.") }
                assertEquals("the key's field still holds the key", "", fieldText("seerr-key"))
                // The page reads the key again from the core once connected: it says so a moment later.
                waitFor("the key is not said saved", 20_000) { shown("A key is saved") }
                rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("seerr-check"))
                SystemClock.sleep(800)
                screenshot("settings")
                back()

                // Discover, from the Home's pills.
                waitFor("the Home offers no Discover", 20_000) { tagged("discover") }
                SystemClock.sleep(800)
                screenshot("home")
                rule.onNodeWithTag("discover").performClick()
                waitFor("Discover did not open", 20_000) { tagged("discover-page") && shown("Harbour Nights") }
                SystemClock.sleep(1_500)
                screenshot("discover")
                rule.onNodeWithTag("discover-page").performScrollToNode(hasTestTag("my-requests"))
                waitFor("my requests do not show", 20_000) { shown("Paper Moons") }
                SystemClock.sleep(800)
                screenshot("my-requests")

                // A film: its page, then asked for, and pending at once.
                rule.onNodeWithTag("discover-page").performScrollToNode(hasTestTag("seerr-$HARBOUR_NIGHTS"))
                rule.onAllNodes(hasTestTag("seerr-$HARBOUR_NIGHTS"))[0].performClick()
                waitFor("the film's page did not open", 20_000) { tagged("request-button") }
                SystemClock.sleep(1_500)
                screenshot("film")
                rule.onNodeWithTag("request-button").performClick()
                waitFor("the film is not said pending", 20_000) { tagged("request-status") && shown("Pending") }
                assertEquals("one request sent", 1, requests.get())
                assertFalse("it can be asked for again", tagged("request-button"))
                SystemClock.sleep(800)
                screenshot("film-requested")
                back()

                // A series, by season.
                waitFor("back on Discover", 10_000) { tagged("discover-page") }
                rule.onNodeWithTag("discover-page").performScrollToNode(hasTestTag("seerr-$COPPER_COAST"))
                rule.onAllNodes(hasTestTag("seerr-$COPPER_COAST"))[0].performClick()
                waitFor("the series' page did not open", 20_000) { tagged("season-2") }
                rule.onNodeWithTag("request-page").performScrollToNode(hasTestTag("request-button"))
                rule.onNodeWithTag("season-2").performClick()
                waitFor("season 2 is still checked", 5_000) { shown("Request 2 seasons") }
                SystemClock.sleep(800)
                screenshot("series")
                rule.onNodeWithTag("request-button").performClick()
                waitFor("the series is not said pending", 20_000) { tagged("request-status") && shown("Pending") }
                assertEquals("one more request sent", 2, requests.get())
                back()
                waitFor("back on Discover", 10_000) { tagged("discover-page") }
                back()

                // The search ends with what the server does not hold.
                waitFor("back on the Home", 10_000) { tagged("discover") && tagged("place-search") }
                rule.onNodeWithTag("place-search").performClick()
                waitFor("no search field", 10_000) { tagged("search-field") }
                rule.onNodeWithTag("search-field").performTextInput("harbour")
                waitFor("the search does not end with Seerr's titles", 20_000) { tagged("not-on-your-server") }
                assertTrue("a title of the library is said not on the server", !shown("The Lighthouse Keeper"))
                SystemClock.sleep(1_500)
                screenshot("search")
            }
        }
    }

    @Test
    fun a_film_asked_for_in_4k_shows_its_4k_state_apart_at_once() {
        val requests = AtomicInteger()
        FakeServer(JELLYFIN, token = TOKEN).use { jellyfin ->
            FakeServer(seerrRoutes(requests, ultraHd = true)).use { seerr ->
                openHarbourNights(jellyfin, seerr)

                // Standard or 4K, in the app's sheet; 4K asked, its state shows apart at once.
                rule.onNodeWithTag("request-button").performClick()
                waitFor("the sheet offers no 4K", 10_000) { tagged("request-4k") && tagged("request-standard") }
                SystemClock.sleep(800)
                screenshot("quality-sheet")
                rule.onNodeWithTag("request-4k").performClick()
                waitFor("the film is not said asked in 4K", 20_000) { tagged("request-status-4k") && shown("4K · Pending") }
                assertEquals("one request sent", 1, requests.get())
                assertFalse("the standard version is said asked", tagged("request-status"))
                assertTrue("the standard version is no longer offered", tagged("request-button"))
                SystemClock.sleep(800)
                screenshot("film-requested-4k")
            }
        }
    }

    @Test
    fun request_is_the_pages_one_wide_button() {
        FakeServer(JELLYFIN, token = TOKEN).use { jellyfin ->
            FakeServer(seerrRoutes(AtomicInteger())).use { seerr ->
                openHarbourNights(jellyfin, seerr)
                SystemClock.sleep(1_500)
                screenshot("film")
                // As Play on a film's page (#309): the page's width, but its margins of 16 dp.
                val page = rule.onNodeWithTag("request-page").fetchSemanticsNode().boundsInRoot
                val button = rule.onNodeWithTag("request-button").fetchSemanticsNode().boundsInRoot
                val margins = with(rule.density) { 32.dp.toPx() }
                assertTrue("Request is not the page's width: $button in $page", button.width >= page.width - margins - 1f)
            }
        }
    }

    /** Seerr set up in the Settings, then the page of Harbour Nights, from Discover. */
    private fun openHarbourNights(jellyfin: FakeServer, seerr: FakeServer) {
        (rule.activity.core as? RustCore)?.seerrPicturesFrom(seerr.address)
        signIn(jellyfin)
        rule.onNodeWithTag("menu").performClick()
        waitFor("the Home's menu has no Settings", 5_000) { tagged("settings-menu") }
        rule.onNodeWithTag("settings-menu").performClick()
        waitFor("the Settings did not open", 10_000) { tagged("settings-page") }
        rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("seerr-test"))
        rule.onNodeWithTag("seerr-address").performTextInput(seerr.address)
        rule.onNodeWithTag("seerr-key").performTextInput(KEY)
        rule.onNodeWithTag("seerr-save").performScrollTo()
        rule.onNodeWithTag("seerr-save").performClick()
        waitFor("Seerr is not said connected", 20_000) { shown("Connected to Seerr 2.7.3.") }
        back()

        waitFor("the Home offers no Discover", 20_000) { tagged("discover") }
        rule.onNodeWithTag("discover").performClick()
        waitFor("Discover did not open", 20_000) { tagged("discover-page") && shown("Harbour Nights") }
        rule.onNodeWithTag("discover-page").performScrollToNode(hasTestTag("seerr-$HARBOUR_NIGHTS"))
        rule.onAllNodes(hasTestTag("seerr-$HARBOUR_NIGHTS"))[0].performClick()
        waitFor("the film's page did not open", 20_000) { tagged("request-button") }
    }

    private companion object {
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val USER_ID = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"

        /** Seerr's API key, invented. */
        const val KEY = "seerr-k3y-5f0c9a7d2e4b6180"
        const val HELD = 9001
        const val HARBOUR_NIGHTS = 9003
        const val PAPER_MOONS = 9005
        const val COPPER_COAST = 7002

        /** A picture of [hue]: a gradient, no text. */
        fun png(hue: Float, width: Int, height: Int): ByteArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val top = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.35f, 0.55f))
            val bottom = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.5f, 0.15f))
            Canvas(bitmap).drawRect(
                0f, 0f, width.toFloat(), height.toFloat(),
                Paint().apply { shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, bottom, Shader.TileMode.CLAMP) },
            )
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        /** What Jellyfin answers, invented: an empty Home, and one film the library holds by its TMDb id. */
        val JELLYFIN: Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"$USER_ID"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[],"TotalRecordCount":0}""",
            "/Sessions/Logout" to "",
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[]",
            "/Items?HasTmdbId=true" to
                """{"Items":[{"Id":"f0000000000000000000000000000001","Name":"The Lighthouse Keeper","Type":"Movie","ProviderIds":{"Tmdb":"$HELD"}}]}""",
            "/Items?SearchTerm=*" to """{"Items":[],"TotalRecordCount":0}""",
            // The search asks for people too.
            "/Persons" to """{"Items":[],"TotalRecordCount":0}""",
        )

        fun title(id: Int, kind: String, name: String, date: String, status: Int?, status4k: Int? = null): String {
            val named = if (kind == "movie") """"title":"$name","releaseDate":"$date"""" else """"name":"$name","firstAirDate":"$date""""
            val info = if (status == null && status4k == null) {
                ""
            } else {
                ""","mediaInfo":{"tmdbId":$id,"status":${status ?: 1}""" + status4k?.let { ""","status4k":$it""" }.orEmpty() + "}"
            }
            return """{"id":$id,"mediaType":"$kind",$named,"overview":"An invented title called $name.","voteAverage":7.4,""" +
                """"posterPath":"/poster-$id.jpg","backdropPath":"/backdrop-$id.jpg"$info}"""
        }

        fun page(vararg results: String) = """{"page":1,"totalPages":1,"totalResults":${results.size},"results":[${results.joinToString(",")}]}"""

        const val CREDITS = """"credits":{"cast":[{"name":"Ines Varga","character":"The keeper","profilePath":"/ines.jpg"},{"name":"Tomas Reed","character":null,"profilePath":null}]}"""

        /** A title's page: its result, then its details. */
        fun details(result: String, extra: String) = result.dropLast(1) + ""","genres":[{"name":"Drama"}],$CREDITS,$extra}"""

        /**
         * Seerr, invented: four titles, the viewer's one request, and what a request changes. With
         * [ultraHd], a 4K Radarr the viewer may ask in 4K, and a request is a 4K one.
         */
        fun seerrRoutes(requests: AtomicInteger, ultraHd: Boolean = false): Map<String, Any> {
            val held = title(HELD, "movie", "The Lighthouse Keeper", "2017-03-10", 5)
            val nights = {
                val asked = if (requests.get() > 0) 2 else null
                if (ultraHd) {
                    title(HARBOUR_NIGHTS, "movie", "Harbour Nights", "2022-11-04", null, status4k = asked)
                } else {
                    title(HARBOUR_NIGHTS, "movie", "Harbour Nights", "2022-11-04", asked)
                }
            }
            val moons = title(PAPER_MOONS, "movie", "Paper Moons", "2023-02-02", 2)
            val coast = { title(COPPER_COAST, "tv", "Copper Coast", "2024-04-02", if (requests.get() > 1) 2 else null) }
            val seasons = """"seasons":[{"seasonNumber":0,"name":"Specials","episodeCount":2},""" +
                """{"seasonNumber":1,"name":"Season 1","episodeCount":8},{"seasonNumber":2,"name":"Season 2","episodeCount":8},""" +
                """{"seasonNumber":3,"name":"Season 3","episodeCount":10}]"""
            val pictures = listOf(HELD, HARBOUR_NIGHTS, PAPER_MOONS, COPPER_COAST).withIndex().flatMap { (at, id) ->
                listOf(
                    "/t/p/w342/poster-$id.jpg" to png(30f + at * 70f, 342, 513),
                    "/t/p/w1280/backdrop-$id.jpg" to png(30f + at * 70f, 1280, 720),
                )
            }
            return mapOf(
                "/api/v1/status" to """{"version":"2.7.3","commitTag":"local"}""",
                "/api/v1/auth/me" to """{"id":1,"displayName":"Owner"}""",
                "/api/v1/user" to """{"pageInfo":{"pages":1,"pageSize":100,"results":2,"page":1},"results":[""" +
                    """{"id":1,"displayName":"Owner","jellyfinUserId":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},""" +
                    """{"id":2,"displayName":"$USER","jellyfinUserId":"$USER_ID"}]}""",
                "/api/v1/discover/trending" to { page(held, nights(), moons, coast()) },
                "/api/v1/discover/movies" to { page(held, nights(), moons) },
                "/api/v1/discover/tv" to { page(coast()) },
                "/api/v1/discover/movies/upcoming" to { page(nights()) },
                "/api/v1/search" to { page(held, nights()) },
                "/api/v1/request?requestedBy=*" to
                    """{"pageInfo":{"pages":1,"pageSize":20,"results":1,"page":1},"results":[{"status":1,"media":{"tmdbId":$PAPER_MOONS,"mediaType":"movie"}}]}""",
                // A POST: the request sent. The list of the viewer's requests names `requestedBy`.
                "/api/v1/request" to {
                    requests.incrementAndGet()
                    """{"id":100,"status":1}"""
                },
                "/api/v1/movie/$HARBOUR_NIGHTS" to { details(nights(), """"runtime":112""") },
                "/api/v1/movie/$PAPER_MOONS" to details(moons, """"runtime":100"""),
                "/api/v1/movie/$HELD" to details(held, """"runtime":95"""),
                "/api/v1/tv/$COPPER_COAST" to { details(coast(), seasons) },
                "/t/p/w342/ines.jpg" to png(200f, 342, 513),
            ) + pictures + if (ultraHd) {
                mapOf(
                    "/api/v1/settings/public" to """{"movie4kEnabled":true,"series4kEnabled":false}""",
                    // The viewer may request (32) and request 4K (1024).
                    "/api/v1/user" to """{"pageInfo":{"pages":1,"pageSize":100,"results":2,"page":1},"results":[""" +
                        """{"id":1,"displayName":"Owner","jellyfinUserId":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","permissions":2},""" +
                        """{"id":2,"displayName":"$USER","jellyfinUserId":"$USER_ID","permissions":1056}]}""",
                    // The viewer's rights, read again at each page.
                    "/api/v1/user/2" to """{"id":2,"displayName":"$USER","jellyfinUserId":"$USER_ID","permissions":1056}""",
                )
            } else {
                emptyMap()
            }
        }
    }
}
