package org.bobine.app

import android.app.UiAutomation
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.AMBER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.COPPER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bottom bar and the top of the Home (#238), on the real app and the real Rust core over the
 * fake server: each place in portrait and in landscape, a narrow phone with the largest font, and
 * the app with no server. A screenshot of each.
 */
class BottomBarOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /**
     * The featured picture first, as the Home showed it before it became a row hidden at first
     * (#284): kept for the fake server's account.
     */
    @Before
    fun featuredFirst() {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(SharedHomeLayouts.NAME, android.content.Context.MODE_PRIVATE)
        SharedHomeLayouts(preferences).keep(ACCOUNT, HomeLayout(listOf(Slots.FEATURED), hidden = emptySet()))
    }

    @After
    fun unfreeze() {
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String, timeoutMs: Long = 20_000): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { shown(text) } }
        return shown(text)
    }

    private fun waitForTag(tag: String, timeoutMs: Long = 20_000): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { tagged(tag) } }
        return tagged(tag)
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    /** Puts the keyboard down, as a phone's Back does: the bar, hidden while typing, comes back. */
    private fun keyboardDown() {
        rule.runOnUiThread {
            val window = rule.activity.window
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        assertTrue("the bar never came back once the keyboard was down", waitForTag("place-lists"))
    }

    private fun signIn(server: FakeServer) {
        rule.waitUntil(20_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
    }

    private fun turn(rotation: Int, portrait: Boolean) {
        automation.setRotation(rotation)
        runCatching {
            rule.waitUntil(10_000) {
                var turned = false
                rule.runOnUiThread {
                    val view = rule.activity.window.decorView
                    val upright = rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                    turned = upright == portrait && (view.height > view.width) == portrait
                }
                turned
            }
        }
        idle()
    }

    /** The bounds of [tag] in the window. */
    private fun bounds(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow

    /**
     * The featured picture's dots apart from its buttons (#357): clearly further than the buttons
     * are from the facts, so that they belong to the picture; whole inside it; and, given the row
     * under the picture by its tag [below], no closer to that row than to the buttons.
     */
    private fun assertDotsApart(below: String? = null) {
        assertTrue("the featured picture shows no dots (tag featured-dots) for its titles", waitForTag("featured-dots"))
        // The facts' line, whichever title shows: its facts are joined by " · ".
        val line = rule.onAllNodes(hasText(" · ", substring = true) and hasAnyAncestor(hasTestTag("featured")))
            .onFirst().fetchSemanticsNode().boundsInWindow
        val play = bounds("featured-play")
        val more = bounds("featured-more")
        val dots = bounds("featured-dots")
        // The buttons may wrap on two lines: the facts meet the first, the dots follow the last.
        val factsGap = minOf(play.top, more.top) - line.bottom
        val dotsGap = dots.top - maxOf(play.bottom, more.bottom)
        assertTrue(
            "the dots are not clearly further from the buttons ($dotsGap px) than the buttons from the facts ($factsGap px)",
            dotsGap >= factsGap * 1.5f,
        )
        val picture = bounds("featured")
        assertTrue(
            "the dots are cut: $dots in $picture",
            dots.left >= picture.left && dots.right <= picture.right && dots.bottom <= picture.bottom + 0.5f && dots.height > 1f,
        )
        if (below != null) {
            val rowGap = bounds(below).top - dots.bottom
            assertTrue("the dots are closer to the row under the picture ($rowGap px) than to the buttons ($dotsGap px)", rowGap >= dotsGap)
        }
    }

    @Test
    fun each_place_shows_under_the_bar_in_portrait_and_landscape() {
        FakeServer(ROUTES + TOP + LISTS, token = TOKEN).use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            signIn(server)
            assertTrue("the Home shows no featured title", waitForTag("featured") && waitForText("Resume from 20m"))
            assertTrue("the Home shows no bar", tagged("places"))
            SystemClock.sleep(1_000)
            screenshot("home")
            assertFalse("the search button stays at the top", tagged("search"))
            assertFalse("the bar still holds the Downloads", tagged("place-downloads"))
            assertEquals("the bar is not of three", 3, rule.onAllNodes(hasAnyAncestor(hasTestTag("places")) and hasTestTag("place-home").or(hasTestTag("place-search")).or(hasTestTag("place-lists"))).fetchSemanticsNodes().size)
            val root = rule.onRoot().fetchSemanticsNode().boundsInWindow
            assertTrue("the bar is not at the bottom", bounds("places").bottom >= root.bottom - 1f)
            assertTrue("the featured title is not under the status bar", bounds("featured").top <= root.top + 1f)
            assertDotsApart(below = "library-Films")

            // More info opens the title's page, the bar under it.
            rule.onNodeWithTag("featured-more").performClick()
            assertTrue("More info opens no page", waitForText("4K HDR10"))
            SystemClock.sleep(800)
            screenshot("film")
            assertTrue("the bar leaves a page opened from the Home", tagged("places"))

            rule.onNodeWithTag("place-search").performClick()
            assertTrue("the search never showed", waitForTag("search-field"))
            rule.onNodeWithTag("search-field").performTextInput("harb")
            assertTrue("the search finds nothing", waitForText("Harbour Lights"))
            SystemClock.sleep(800)
            screenshot("search")
            keyboardDown()

            rule.onNodeWithTag("place-lists").performClick()
            assertTrue("the Favorites never showed", waitForText("Amber Fields"))
            SystemClock.sleep(800)
            screenshot("favorites")

            // Each place kept its page: the Home its film, the search its results.
            rule.onNodeWithTag("place-search").performClick()
            assertTrue("the search lost its results", waitForText("Harbour Lights"))
            // Each tap on Search opens the keyboard (#300), which hides the bar.
            keyboardDown()
            rule.onNodeWithTag("place-home").performClick()
            assertTrue("the Home lost the film's page", waitForText("4K HDR10"))
            // A second tap goes back to the Home's first page; Back from another place, to the Home.
            rule.onNodeWithTag("place-home").performClick()
            assertTrue("a second tap does not go back to the Home", waitForTag("featured"))
            rule.onNodeWithTag("place-lists").performClick()
            assertTrue(waitForText("Amber Fields"))
            back()
            assertTrue("Back from the Favorites does not go to the Home", waitForTag("featured"))

            // The Downloads, from the Home's menu (#294): Downloads, Open a file, Settings, Sign out.
            rule.onNodeWithTag("menu").performClick()
            assertTrue("the menu has no Downloads", waitForTag("menu-downloads"))
            val order = listOf("Downloads", "Open a file", "Settings", "Sign out")
                .map { rule.onNode(hasText(it), useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.top }
            assertEquals("the menu is not in its order", order.sorted(), order)
            SystemClock.sleep(600)
            screenshot("menu")
            rule.onNodeWithTag("menu-downloads").performClick()
            assertTrue("the downloads never showed", waitForTag("downloads-title"))
            SystemClock.sleep(800)
            screenshot("downloads")
            back()
            assertTrue("Back from the Downloads does not return to the Home", waitForTag("featured") && !tagged("downloads-title"))

            // A download's notification opens them too.
            DownloadNotices(rule.activity).notification(null).contentIntent.send()
            assertTrue("the notification does not open the Downloads", waitForTag("downloads-title"))
            back()
            assertTrue("Back from the notification's Downloads does not return to the Home", waitForTag("featured"))

            // A swipe brings the next title.
            rule.onNodeWithTag("featured").performTouchInput { swipeLeft() }
            assertTrue("a swipe does not bring the next title", waitForText("TV-MA"))
            SystemClock.sleep(1_000)
            screenshot("home-swiped")

            turn(UiAutomation.ROTATION_FREEZE_90, portrait = false)
            assertTrue("the Home is gone in landscape", waitForTag("featured"))
            SystemClock.sleep(1_000)
            screenshot("home-landscape")
            assertFalse("the dots show in landscape", tagged("featured-dots"))
            val window = rule.onRoot().fetchSemanticsNode().boundsInWindow
            val picture = bounds("featured")
            assertTrue("the picture takes more than 60 % of the height: $picture in $window", picture.height <= window.height * 0.6f + 1f)
            assertTrue("the bar is not at the bottom in landscape", bounds("places").bottom >= window.bottom - 1f)
            rule.onNodeWithTag("place-search").performClick()
            assertTrue("the search lost its results in landscape", waitForText("Harbour Lights"))
            SystemClock.sleep(800)
            screenshot("search-landscape")
            keyboardDown()
            rule.onNodeWithTag("place-home").performClick()
            assertTrue(waitForTag("featured"))
            rule.onNodeWithTag("menu").performClick()
            assertTrue(waitForTag("menu-downloads"))
            rule.onNodeWithTag("menu-downloads").performClick()
            assertTrue(waitForTag("downloads-title"))
            SystemClock.sleep(800)
            screenshot("downloads-landscape")
        }
    }

    @Test
    fun the_places_survive_the_app_being_closed_by_the_system() {
        FakeServer(ROUTES + TOP + LISTS, token = TOKEN).use { server ->
            signIn(server)
            assertTrue("the Home never came", waitForTag("featured"))
            rule.onNodeWithTag("place-search").performClick()
            rule.onNodeWithTag("search-field").performTextInput("harb")
            assertTrue(waitForText("The Quiet Harbour"))
            rule.onAllNodes(hasText("The Quiet Harbour")).onFirst().performClick()
            assertTrue("the film's page never came", waitForText("4K HDR10"))
            rule.activityRule.scenario.recreate()
            assertTrue("the app does not open on the search's film again", waitForText("4K HDR10"))
            SystemClock.sleep(800)
            screenshot("film-again")
            back()
            assertTrue("Back from the film does not go to the search", waitForTag("search-field"))
            back()
            assertTrue("Back from the search does not go to the Home", waitForTag("featured"))
        }
    }

    @Test
    fun the_home_and_the_bar_fit_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES + TOP + LISTS, token = TOKEN).use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            signIn(server)
            assertTrue("the Home never came", waitForTag("featured"))
            fun narrow(fontScale: Float) = rule.runOnUiThread {
                rule.activity.setContent {
                    val density = LocalDensity.current
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                                    App(rule.activity.core, Phone.downloads(rule.activity))
                                }
                            }
                        }
                    }
                }
            }
            // The dots at 360 dp with the phone's own font first (#357).
            narrow(rule.density.fontScale)
            assertTrue("the Home never came", waitForTag("featured-play"))
            SystemClock.sleep(1_000)
            screenshot("narrow-dots")
            assertDotsApart()
            narrow(LARGEST_FONT)
            assertTrue("the Home never came", waitForTag("featured-play"))
            SystemClock.sleep(1_000)
            screenshot("narrow")
            // The buttons on two lines: the dots as far from the last, nothing cut.
            assertDotsApart()
            val width = with(rule.density) { NARROW.dp.toPx() }
            listOf("featured-play", "featured-more", "place-home", "place-search", "place-lists").forEach { tag ->
                val node = bounds(tag)
                assertTrue("$tag is cut: $node in $width", node.left >= 0f && node.right <= width + 0.5f && node.width > 1f)
            }
            val play = bounds("featured-play")
            val bar = bounds("places")
            assertTrue("Play is under the bar: $play, $bar", play.bottom <= bar.top)
            // The bar's names grow no more than the system's bars' do: none is cut.
            listOf("place-home" to "Home", "place-search" to "Search", "place-lists" to "Favorites").forEach { (tag, name) ->
                val layouts = mutableListOf<TextLayoutResult>()
                rule.onNode(hasText(name) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                // Cut means an ellipsis, a second line, or a line wider than the room its item leaves
                // it (its bounds less its 4 dp each side). The line is centred in the room the layout
                // was given, so its right edge says nothing alone: its own width is what fits or not.
                val text = layouts.single()
                val line = text.getLineRight(0) - text.getLineLeft(0)
                val room = bounds(tag).width - with(rule.density) { 8.dp.toPx() }
                val numbers = "ellipsized ${text.isLineEllipsized(0)}, lines ${text.lineCount}, " +
                    "line ${text.getLineLeft(0)}..${text.getLineRight(0)} ($line wide) in a room of $room"
                assertFalse(
                    "the bar's $name is cut at the largest font: $numbers",
                    text.isLineEllipsized(0) || text.lineCount > 1 || line > room + 0.5f,
                )
            }
        }
    }

    @Test
    fun with_no_server_the_app_opens_on_the_downloads_and_the_home_says_why() {
        val routes = ROUTES + TOP + LISTS
        val port = FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            assertTrue("the Home never came", waitForTag("featured"))
            server.port
        }
        // The app again, the server gone: it opens on the downloads, the bar there.
        rule.activityRule.scenario.recreate()
        assertTrue("with no server the app does not open on the downloads", waitForTag("downloads-title", 40_000) && waitForTag("offline"))
        assertTrue("the bar is gone with no server", tagged("places"))
        SystemClock.sleep(800)
        screenshot("offline-downloads")
        // Back: the Home under them, saying why, with a way back to them.
        back()
        assertTrue("the Home does not say the server cannot be reached", waitForTag("unreachable") && waitForTag("unreachable-downloads"))
        SystemClock.sleep(800)
        screenshot("offline-home")
        rule.onNodeWithTag("place-search").performClick()
        assertTrue("the search does not say the server cannot be reached", waitForTag("unreachable"))
        rule.onNodeWithTag("unreachable-downloads").performClick()
        assertTrue("the Home's Downloads button does not go back there", waitForTag("downloads-title"))

        // The server back by itself (the retry every 30 s): the downloads stay, online again.
        FakeServer(routes, token = TOKEN, port = port).use {
            runCatching { rule.waitUntil(RETRY_EVERY_MS + 20_000) { !tagged("offline") } }
            assertFalse("the app never saw the server back", tagged("offline"))
            assertTrue("the server back threw the downloads to the Home", tagged("downloads-title") && !tagged("featured"))
            screenshot("online-downloads")
            // The Home under them, which said it could not be reached, loads now.
            back()
            assertTrue("the Home does not load once the server is back", waitForTag("featured"))
        }

        // Try again pressed on the downloads, the server back: the Home.
        rule.activityRule.scenario.recreate()
        assertTrue("with no server the app does not open on the downloads", waitForTag("retry", 40_000))
        FakeServer(routes, token = TOKEN, port = port).use {
            rule.onNodeWithTag("retry").performClick()
            assertTrue("Try again does not show the Home", waitForTag("featured", 40_000))
            assertFalse("the Downloads stay over the Home once the server answered", tagged("downloads-title"))
            assertEquals("the bar is not on the Home", 1, rule.onAllNodes(hasTestTag("places")).fetchSemanticsNodes().size)
            SystemClock.sleep(800)
            screenshot("back-online")
        }
    }

    @Test
    fun one_featured_title_shows_no_dots_and_leaves_no_room_for_them() {
        FakeServer(ROUTES + LONG_TOP + LISTS, token = TOKEN).use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            signIn(server)
            assertTrue("the Home never came", waitForTag("featured-play"))
            SystemClock.sleep(1_000)
            screenshot("one-title")
            assertFalse("one title shows dots", tagged("featured-dots"))
            // Only the text's own bottom margin under the buttons, none kept for dots.
            val room = bounds("featured").bottom - maxOf(bounds("featured-play").bottom, bounds("featured-more").bottom)
            val margin = with(rule.density) { 12.dp.toPx() }
            assertTrue("one title leaves room for dots under its buttons: $room px for a margin of $margin px", room <= margin + 1f)
        }
    }

    @Test
    fun a_long_title_with_the_largest_font_stays_under_the_menu_in_landscape() {
        FakeServer(ROUTES + LONG_TOP + LISTS, token = TOKEN).use { server ->
            turn(UiAutomation.ROTATION_FREEZE_90, portrait = false)
            signIn(server)
            assertTrue("the Home never came", waitForTag("featured"))
            rule.runOnUiThread {
                rule.activity.setContent {
                    val density = LocalDensity.current
                    BobineTheme {
                        CompositionLocalProvider(LocalDensity provides Density(density.density, LARGEST_FONT)) {
                            App(rule.activity.core, Phone.downloads(rule.activity))
                        }
                    }
                }
            }
            assertTrue("the long title never showed", waitForText(LONG_TITLE.take(20)))
            SystemClock.sleep(1_000)
            screenshot("long-title")
            val title = rule.onAllNodes(hasText(LONG_TITLE.take(20), substring = true)).onFirst().fetchSemanticsNode().boundsInWindow
            val menu = bounds("menu")
            assertTrue("the title goes over the menu: $title, $menu", title.top >= menu.bottom)
            val play = bounds("featured-play")
            assertTrue("Play is under the bar: $play", play.bottom <= bounds("places").top)
        }
    }

    companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f

        /** The title drawn as an image, cream on nothing: what a server's logo looks like. */
        fun logo(): ByteArray {
            val bitmap = Bitmap.createBitmap(800, 220, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(0xEC, 0xE5, 0xD8)
                textSize = 120f
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            Canvas(bitmap).drawText("HARBOUR", 20f, 160f, paint)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        /** The fake server's account, as the core names it: `<server id>/<user id>`. */
        const val ACCOUNT = "a1b2c3d4e5f60718293a4b5c6d7e8f90/0f1e2d3c4b5a69788796a5b4c3d2e1f0"

        /** The server's featured titles: a film started with its logo, a series, a film. */
        val TOP: Map<String, Any> = mapOf(
            "/Items?IncludeItemTypes=Movie,Series&SortBy=DateCreated" to items(
                """{"Id":"$HARBOUR","Name":"The Quiet Harbour","Type":"Movie","ProductionYear":1998,"RunTimeTicks":66000000000,"CommunityRating":7.4,"OfficialRating":"PG-13",""" +
                    """"ImageTags":{"Primary":"p-$HARBOUR","Logo":"l-$HARBOUR"},"BackdropImageTags":["b-$HARBOUR"],"UserData":{"PlaybackPositionTicks":12000000000,"Played":false}}""",
                """{"Id":"$TIDEWATER","Name":"Tidewater","Type":"Series","ProductionYear":2021,"CommunityRating":8.4,"OfficialRating":"TV-MA","ImageTags":{"Primary":"p-$TIDEWATER"},"BackdropImageTags":["b-$TIDEWATER"]}""",
                film(COPPER, "Copper Sky", 1987),
            ),
            "/Items/$HARBOUR/Images/Logo" to logo(),
        )

        const val LONG_TITLE = "The Lighthouse Keeper and the Winter That Never Ended"

        /** A featured title with a long name and no logo. */
        val LONG_TOP: Map<String, Any> = mapOf(
            "/Items?IncludeItemTypes=Movie,Series&SortBy=DateCreated" to items(film(AMBER, LONG_TITLE, 2011)),
        )

        /** The Favorites: two films, no playlist. */
        val LISTS: Map<String, Any> = mapOf(
            "/Items?Filters=IsFavorite" to items(
                film(AMBER, "Amber Fields", 2011, ""","UserData":{"IsFavorite":true,"Played":false}"""),
                film(HARBOUR, "The Quiet Harbour", 1998, ""","UserData":{"IsFavorite":true,"Played":false}"""),
            ),
            "/Items?IncludeItemTypes=Playlist" to items(),
        )
    }
}
