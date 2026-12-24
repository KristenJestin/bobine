package org.bobine.app

import android.graphics.Bitmap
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.abs
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR_DETAIL
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.SEASON_2
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TIDEWATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.episode
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Small defects seen on a real phone (#282), in the real app over the real Rust core and a fake
 * server inside the test (the browsing test's invented titles): the clock over a scrolled page, a
 * caption under its title, a long name in a cast. A screenshot of each.
 */
class RealPhoneOnTheEmulatorTest : EmulatorTest() {
    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { condition() } }
        return condition()
    }

    private fun waitFor(text: String) = waitUntil { shown(text) }

    private fun waitForTag(tag: String) = waitUntil { tagged(tag) }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    /** The words [text] themselves, not the poster or the face whose press holds them. */
    private fun words(text: String): SemanticsNodeInteraction = rule.onAllNodes(hasText(text), useUnmergedTree = true).onFirst()

    private fun bounds(text: String): Rect = words(text).fetchSemanticsNode().boundsInRoot

    private fun layout(text: String): TextLayoutResult {
        val laid = mutableListOf<TextLayoutResult>()
        words(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(laid) }
        return laid.first()
    }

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
                                App(rule.activity.core, Phone.downloads(rule.activity))
                            }
                        }
                    }
                }
            }
        }
        assertTrue("the Home never showed", waitFor("Continue watching"))
    }

    /** A poster of the library [library] (`Films`, `Series`), tapped in its grid: its page opens at its top. */
    private fun openFromTheLibrary(library: String, title: String) {
        tap(library)
        assertTrue("the library $library never showed", waitUntil { rule.onAllNodes(hasText(title) and hasAnyAncestor(hasTestTag("grid"))).fetchSemanticsNodes().isNotEmpty() })
        rule.onAllNodes(hasText(title) and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
    }

    /** How much of the window's top the status bar takes, in pixels. */
    private fun statusBar(): Int {
        var top = 0
        rule.runOnUiThread {
            top = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        }
        return top
    }

    /**
     * How far from the ground's ink the middle of the status bar is on [shot], the clock and the
     * icons at its ends left out: 0 where the ground hides what passes under it.
     */
    private fun underTheClock(shot: Bitmap, top: Int): Int {
        var farthest = 0
        for (y in 0 until top) {
            for (x in shot.width * 35 / 100 until shot.width * 65 / 100) {
                val pixel = shot.getPixel(x, y)
                farthest = maxOf(
                    farthest,
                    abs(android.graphics.Color.red(pixel) - 0x14),
                    abs(android.graphics.Color.green(pixel) - 0x12),
                    abs(android.graphics.Color.blue(pixel) - 0x0F),
                )
            }
        }
        return farthest
    }

    /** At its top, [page]'s picture runs behind the clock; scrolled, what passes under the clock does not show there. */
    private fun clockStaysReadable(page: String) {
        // The backdrop comes.
        SystemClock.sleep(1_500)
        val top = statusBar()
        assertTrue("the window has no status bar", top > 0)
        val atTop = screenshot("$page-top")
        assertTrue("at its top, $page's picture does not run behind the status bar", underTheClock(atTop, top) > PICTURE)
        val before = rule.onNodeWithTag("play").fetchSemanticsNode().boundsInRoot
        val by = with(rule.density) { SCROLL.dp.toPx() }
        rule.onNodeWithTag(page).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        idle()
        SystemClock.sleep(800)
        val scrolled = screenshot("$page-scrolled")
        val after = rule.onNodeWithTag("play").fetchSemanticsNode().boundsInRoot
        assertTrue("$page did not scroll: Play from $before to $after", before.top - after.top >= by - 1f)
        val seen = underTheClock(scrolled, top)
        assertTrue("on $page, what passes under the clock shows through it: $seen from the ground", seen <= HIDDEN)
    }

    /** [caption] follows [title] closely, set at a line of its [size] in sp. */
    private fun follows(what: String, title: Rect, caption: Rect, size: Int) {
        val line = with(rule.density) { (size * 1.5f).sp.toPx() }
        val gap = with(rule.density) { 7.dp.toPx() }
        assertTrue("$what is set on a line too tall: ${caption.height} px for $size sp", caption.height <= line)
        assertTrue("$what is far under its title: $title, $caption", caption.top - title.bottom <= gap)
    }

    @Test
    fun a_scrolled_page_keeps_the_clock_readable() {
        // Pages long enough to scroll on any screen.
        val tides = (1..12).map { n ->
            episode("e00000000000000000000000000002${"%02d".format(n)}", "Tide $n", SEASON_2, 2, n, TIDEWATER, "Tidewater")
        }
        val routes = ROUTES + mapOf(
            "/Items/$HARBOUR" to HARBOUR_DETAIL.replace(OVERVIEW, List(12) { OVERVIEW }.joinToString(" ")),
            "/Shows/$TIDEWATER/Episodes?SeasonId=$SEASON_2" to items(*tides.toTypedArray()),
        )
        FakeServer(routes, token = TOKEN).use { server ->
            signIn(server)
            openFromTheLibrary("Films", "The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("4K HDR10") && waitForTag("play"))
            // The overview shows three lines until it is unfolded (#283): unfolded, it makes the page long.
            assertTrue("the long overview does not unfold", waitUntil { rule.onAllNodes(hasTestTag("overview") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() })
            rule.onNodeWithTag("overview").performSemanticsAction(SemanticsActions.OnClick)
            idle()
            clockStaysReadable("film")
            back()
            back()
            assertTrue("Back did not return to the Home", waitFor("Continue watching"))
            openFromTheLibrary("Series", "Tidewater")
            assertTrue("the series' page never showed", waitForTag("series") && waitForTag("play") && waitFor("Season 2"))
            clockStaysReadable("series")
        }
    }

    @Test
    fun the_cast_is_aligned_with_the_page() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openFromTheLibrary("Films", "The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("4K HDR10"))
            rule.onNodeWithTag("cast").performScrollTo()
            SystemClock.sleep(600)
            screenshot("cast")
            // The first face starts where the page's words do, 16 dp in (#309).
            val edge = with(rule.density) { 16.dp.toPx() }
            val face = rule.onAllNodes(hasTestTag("cast-face"), useUnmergedTree = true).onFirst().fetchSemanticsNode().boundsInRoot
            assertTrue("the first face starts at ${face.left} px, the page at $edge px", abs(face.left - edge) <= 1f)
            assertTrue("the faces start further right than their heading: $face, ${bounds("Cast")}", abs(face.left - bounds("Cast").left) <= 1f)
        }
    }

    @Test
    fun a_caption_sits_under_its_title() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasText("Copper Sky")) }
            assertTrue("the Home shows no Copper Sky", waitFor("Copper Sky"))
            SystemClock.sleep(600)
            screenshot("posters")
            follows("a poster's year", bounds("Copper Sky"), bounds("1987"), 12)

            openFromTheLibrary("Series", "Tidewater")
            assertTrue("the series' page shows no episode", waitFor("1. Low Water"))
            runCatching { rule.onNodeWithTag("series").performScrollToNode(hasText("1. Low Water", substring = true)) }
            SystemClock.sleep(600)
            screenshot("episodes")
            // Low Water is started: it says the time left where an episode says its length (#283).
            follows("an episode's time left", bounds("1. Low Water"), bounds("40m left"), 12)
            assertTrue("an episode's title is set on a line too tall", layout("1. Low Water").let { it.size.height / it.lineCount } <= with(rule.density) { (14 * 1.5f).sp.toPx() })
            back()
            back()

            assertTrue("Back did not return to the Home", waitFor("Continue watching"))
            openFromTheLibrary("Films", "The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("4K HDR10"))
            rule.onNodeWithTag("cast").performScrollTo()
            SystemClock.sleep(600)
            screenshot("cast")
            follows("a person's role", bounds("Tomas Brell"), bounds("Keeper"), 11)

            // With the largest font, nothing is cut.
            narrowWithTheLargestFont()
            runCatching { rule.onNodeWithTag("home").performScrollToNode(hasText("Copper Sky")) }
            assertTrue("the Home shows no Copper Sky", waitFor("Copper Sky"))
            SystemClock.sleep(600)
            screenshot("posters-largest-font")
            val year = layout("1987")
            assertFalse(
                "a poster's year is cut with the largest font: ${year.size} for ${year.multiParagraph.width} x ${year.multiParagraph.height}, ${year.lineCount} line",
                year.didOverflowHeight,
            )
            val tallest = with(rule.density) { (12 * LARGEST_FONT).sp.toPx() }
            assertTrue("a poster's year is cut with the largest font: ${bounds("1987").height} px for $tallest", bounds("1987").height >= tallest)
        }
    }

    @Test
    fun a_name_in_the_cast_stays_on_one_line() {
        val long = HARBOUR_DETAIL.replace(
            """{"Name":"Tomas Brell",""",
            """{"Name":"$LONG_NAME","Id":"90000000000000000000000000000003","Role":"$LONG_ROLE","Type":"Actor"},{"Name":"Tomas Brell",""",
        )
        FakeServer(ROUTES + mapOf("/Items/$HARBOUR" to long), token = TOKEN).use { server ->
            signIn(server)
            openFromTheLibrary("Films", "The Quiet Harbour")
            assertTrue("the film's page never showed", waitFor("4K HDR10"))
            rule.onNodeWithTag("cast").performScrollTo()
            assertTrue("the cast shows no long name", waitUntil { rule.onAllNodes(hasText(LONG_NAME), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() })
            SystemClock.sleep(600)
            screenshot("long-name")
            for (text in listOf(LONG_NAME, LONG_ROLE, "Tomas Brell", "Keeper")) {
                val laid = layout(text)
                assertEquals("$text is not on one line", 1, laid.lineCount)
                val box = bounds(text)
                val middle = box.left + (laid.getLineLeft(0) + laid.getLineRight(0)) / 2
                // An ellipsis ends a cut line a little short of its box.
                val off = with(rule.density) { 4.dp.toPx() }
                assertTrue("$text is not centred under the photo: its line's middle at $middle in $box", abs(middle - box.center.x) <= off)
            }
            assertTrue("a long name is not cut on its line", layout(LONG_NAME).hasVisualOverflow)
            // The whole name is still in the words a screen reader says.
            val said = words(LONG_NAME).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString()
            assertEquals(LONG_NAME, said)
        }
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f

        /** How far from the ground a picture under the clock is, at the least. */
        const val PICTURE = 40

        /** How far from the ground what the ground hides may still be. */
        const val HIDDEN = 8

        /** How far the pages are scrolled, in dp. */
        const val SCROLL = 160

        const val OVERVIEW = "A lighthouse keeper finds a boat with no crew."

        const val LONG_NAME = "Maximiliana Featherstonehaugh-Oyelaran"
        const val LONG_ROLE = "The lighthouse keeper's eldest daughter"
    }
}
