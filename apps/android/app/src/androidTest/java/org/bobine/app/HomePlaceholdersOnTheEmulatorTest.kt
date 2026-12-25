package org.bobine.app

import android.app.UiAutomation
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.LARGEST_FONT
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.LISTS
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.NARROW
import org.bobine.app.BottomBarOnTheEmulatorTest.Companion.TOP
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.TOKEN
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.HomeOrderOnTheEmulatorTest.Companion.FILMS_ROW
import org.bobine.app.HomeOrderOnTheEmulatorTest.Companion.SERIES_ROW
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Home's placeholders (#323), in the real app over the real Rust core and a fake server inside
 * the test (invented titles): the titles in progress held back by the test, a server that answers
 * late, the app opened again on that Home. The placeholders have the shape of the viewer's rows,
 * in their order, and each row comes where its placeholder stood. A screenshot of each.
 */
class HomePlaceholdersOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** While a gate is here, the server holds the Home's titles in progress until it opens. */
    @Volatile
    private var gate: CountDownLatch? = null

    /** Held already (a turn of the phone asked the Home again), the same gate holds it. */
    private fun hold() {
        if (gate == null) gate = CountDownLatch(1)
    }

    private fun release() {
        gate?.countDown()
        gate = null
    }

    @After
    fun unfreeze() {
        release()
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private fun server(): FakeServer {
        val resume = ROUTES.getValue("/UserItems/Resume")
        val held: () -> Any? = {
            gate?.await(60, TimeUnit.SECONDS)
            resume
        }
        return FakeServer(ROUTES + TOP + LISTS + mapOf("/UserItems/Resume" to held), token = TOKEN)
    }

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun until(what: String, condition: () -> Boolean) = waitFor(what, 20_000, condition)

    private fun signIn(server: FakeServer) {
        until("the sign-in never showed") { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        until("the Home never showed") { shown("Continue watching") }
    }

    private fun turn(rotation: Int, portrait: Boolean) {
        automation.setRotation(rotation)
        until("the phone does not turn") {
            var turned = false
            rule.runOnUiThread {
                val view = rule.activity.window.decorView
                val upright = rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                turned = upright == portrait && (view.height > view.width) == portrait
            }
            turned
        }
        idle()
    }

    /** How many times the app was opened in this test. */
    private var opened = 0

    /**
     * The app opened again, signed in, with no Home kept: its Home made anew, [narrow] 360 dp wide
     * with the largest font. A Home kept by the start before shows at once (#324), so only a start
     * with nothing kept shows the placeholders.
     */
    private fun reopen(narrow: Boolean = false) {
        File(rule.activity.filesDir, "home.json").delete()
        val round = ++opened
        rule.runOnUiThread {
            rule.activity.setContent {
                key(round) {
                    BobineTheme {
                        if (narrow) {
                            val density = LocalDensity.current
                            Box(Modifier.fillMaxSize().background(Ink)) {
                                Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                    CompositionLocalProvider(LocalDensity provides Density(density.density, LARGEST_FONT)) {
                                        App(rule.activity.core, Phone.downloads(rule.activity))
                                    }
                                }
                            }
                        } else {
                            App(rule.activity.core, Phone.downloads(rule.activity))
                        }
                    }
                }
            }
        }
    }

    /** The Home held back, the app opened again: its placeholders, once they show. */
    private fun placeholders(narrow: Boolean = false) {
        hold()
        reopen(narrow)
        until("the Home shows no placeholder while it is on its way") { tagged(PLACEHOLDER_CARD) }
        // The placeholders' own entrance is over.
        SystemClock.sleep(800)
        idle()
    }

    private fun nodes(matcher: SemanticsMatcher): List<SemanticsNode> = rule.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()

    private fun tagStarting(prefix: String) = SemanticsMatcher("a tag starting with $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun SemanticsNode.tag() = config.getOrNull(SemanticsProperties.TestTag).orEmpty()

    /** The rows of placeholders, top to bottom, by the rows' names. */
    private fun placeholderRows(): List<String> =
        nodes(tagStarting(PLACEHOLDER_ROW)).sortedBy { it.positionInRoot.y }.map { it.tag().removePrefix(PLACEHOLDER_ROW) }

    /**
     * Every poster's placeholder is 2:3 and a poster's width, every wide one 16:9 and a wide card's
     * width, inside its row (their sizes are their own, the screen's edge cutting none of them).
     */
    private fun assertShapes(step: String, posters: Boolean = true) {
        val px = { dp: Int -> with(rule.density) { dp.dp.toPx() } }
        val rows = nodes(tagStarting(PLACEHOLDER_ROW))
        assertTrue("$step: no row of placeholders", rows.isNotEmpty())
        var found = 0
        var wides = 0
        for (row in rows) {
            val top = row.positionInRoot.y
            val bottom = top + row.size.height
            for ((tag, ratio, width) in listOf(Triple(PLACEHOLDER_POSTER, 3f / 2f, POSTER_DP), Triple(PLACEHOLDER_WIDE, 9f / 16f, WIDE_DP))) {
                for (picture in nodes(hasTestTag(tag) and hasAnyAncestor(hasTestTag(row.tag())))) {
                    val size = picture.size
                    val at = picture.positionInRoot.y
                    assertEquals("$step: a placeholder of ${row.tag()} is not as wide as its card: $size", px(width), size.width.toFloat(), 1.5f)
                    assertEquals("$step: a placeholder of ${row.tag()} is not ${if (ratio > 1f) "2:3" else "16:9"}: $size", size.width * ratio, size.height.toFloat(), 1.5f)
                    assertTrue("$step: a placeholder is out of ${row.tag()}: $at, ${size.height} in $top..$bottom", at >= top - 0.5f && at + size.height <= bottom + 0.5f)
                    if (tag == PLACEHOLDER_POSTER) found++ else wides++
                }
            }
        }
        // The pills' placeholders say nothing: a test or TalkBack looking for a library finds none.
        assertFalse("$step: a pill's placeholder reads as a library", shown("Films") || shown("Series"))
        if (posters) assertTrue("$step: no poster's placeholder", found > 0)
        assertTrue("$step: no wide card's placeholder", wides > 0)
    }

    /** Where the first card of the row [key] starts, from the cards found by [card]. */
    private fun firstCard(key: String, row: String, card: SemanticsMatcher): Offset =
        nodes(card and hasAnyAncestor(hasTestTag("$row$key"))).minByOrNull { it.positionInRoot.x }?.positionInRoot
            ?: error("the row $key has no card")

    @Test
    fun the_homes_placeholders_have_the_shape_of_the_rows() {
        server().use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            signIn(server)
            placeholders()
            screenshot("portrait")
            assertShapes("portrait")

            turn(UiAutomation.ROTATION_FREEZE_90, portrait = false)
            // A turn may make the activity again: its Home is on its way once more.
            until("the Home shows no placeholder in landscape") { tagged(PLACEHOLDER_CARD) }
            SystemClock.sleep(800)
            idle()
            screenshot("landscape")
            // Low, the screen holds Continue watching alone above the bar: no poster is drawn.
            assertShapes("landscape", posters = false)

            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            placeholders(narrow = true)
            screenshot("narrow-largest-font")
            assertShapes("narrow with the largest font")

            release()
            until("the Home never came") { tagged("wide-$HARBOUR") }
            assertFalse("a placeholder stays under the Home", tagged(PLACEHOLDER_CARD))
            SystemClock.sleep(1_000)
            screenshot("narrow-largest-font-home")
        }
    }

    @Test
    fun the_rows_come_where_their_placeholders_stood() {
        server().use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            signIn(server)
            placeholders()
            val before = screenshot("placeholders")
            val rows = listOf(Slots.CONTINUE_WATCHING, Slots.NEXT_UP)
            assertEquals("the first two rows of placeholders are not the Home's", rows, placeholderRows().take(2))
            val placed = rows.associateWith { firstCard(it, PLACEHOLDER_ROW, hasTestTag(PLACEHOLDER_CARD)) }
            // The libraries' tiles (#384) come where their placeholders stood, as high.
            val waitedTile = nodes(hasTestTag(PLACEHOLDER_TILE)).firstOrNull()?.boundsInRoot
            assertNotNull("the libraries' placeholders are not tiles", waitedTile)

            release()
            until("the Home never came") { tagged("wide-$HARBOUR") && tagged("row-${Slots.NEXT_UP}") }
            // The rows' own entrance is over.
            SystemClock.sleep(1_000)
            idle()
            screenshotAfter("home", before)
            assertFalse("a placeholder stays under the Home", tagged(PLACEHOLDER_CARD))
            val tile = rule.onNodeWithTag("library-Films").fetchSemanticsNode().boundsInRoot
            assertTrue(
                "the libraries' tiles do not come where their placeholders stood: $waitedTile, $tile",
                waitedTile != null && abs(waitedTile.top - tile.top) <= 1f && abs(waitedTile.height - tile.height) <= 1f,
            )
            val came = mapOf(
                Slots.CONTINUE_WATCHING to firstCard(Slots.CONTINUE_WATCHING, "row-", hasTestTag("wide-$HARBOUR")),
                Slots.NEXT_UP to firstCard(Slots.NEXT_UP, "row-", tagStarting("poster-")),
            )
            for (row in rows) {
                val placeholder = placed.getValue(row)
                val card = came.getValue(row)
                assertTrue(
                    "the first card of $row does not come where its placeholder stood: $placeholder, $card",
                    abs(placeholder.x - card.x) <= 1f && abs(placeholder.y - card.y) <= 1f,
                )
            }
        }
    }

    @Test
    fun the_placeholders_follow_edit_home() {
        server().use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            signIn(server)

            // Recently added in Films moved first, Next up hidden.
            editHome()
            repeat(3) { talkBack(FILMS_ROW, "Move up") }
            rule.onNodeWithTag("show-${Slots.NEXT_UP}").performClick()
            idle()
            closeSheet()
            placeholders()
            val moved = listOf(FILMS_ROW, Slots.CONTINUE_WATCHING, Slots.MY_LIST, SERIES_ROW, Slots.PLAYLISTS)
            var shown = placeholderRows()
            val follow = cameTo {
                shown = placeholderRows()
                shown.size >= 2 && moved.take(shown.size) == shown
            }
            screenshot("moved")
            assertTrue("the placeholders are not the rows moved and hidden: $shown", follow)
            assertFalse("a row hidden has placeholders", Slots.NEXT_UP in shown)
            assertFalse("the featured picture, hidden, has a placeholder", tagged(FEATURED_PLACEHOLDER))

            // The featured picture shown, first: its placeholder on top, under the status bar.
            release()
            until("the Home never came") { tagged("home") }
            editHome()
            rule.onNodeWithTag("show-${Slots.FEATURED}").performClick()
            idle()
            closeSheet()
            placeholders()
            cameTo { tagged(FEATURED_PLACEHOLDER) && placeholderRows().firstOrNull() == FILMS_ROW }
            screenshot("featured-first")
            assertTrue("the featured picture has no placeholder", tagged(FEATURED_PLACEHOLDER))
            val picture = nodes(hasTestTag(FEATURED_PLACEHOLDER)).single()
            assertTrue("the featured picture's placeholder is not on top", picture.positionInRoot.y <= 1f)
            val rows = placeholderRows()
            assertEquals("the rows' placeholders do not follow the featured picture", FILMS_ROW, rows.firstOrNull())
            assertTrue(
                "the rows' placeholders start inside the featured picture's",
                nodes(tagStarting(PLACEHOLDER_ROW)).all { it.positionInRoot.y >= picture.positionInRoot.y + picture.size.height },
            )
        }
    }

    /**
     * Whether [condition] comes true within 10 s. The order is read after the placeholders first
     * show, and a row it adds waits its own 400 ms before it shows: the test waits for that, then
     * asserts what it saw, so a Home that never follows the order still fails.
     */
    private fun cameTo(condition: () -> Boolean): Boolean = runCatching { rule.waitUntil(10_000, condition) }.isSuccess

    private fun editHome() {
        rule.onNodeWithTag("home").performScrollToNode(hasTestTag("edit-home"))
        rule.onNodeWithTag("edit-home").performClick()
        until("Edit Home opens no sheet") { tagged("edit-home-sheet") }
        SystemClock.sleep(600)
        idle()
    }

    private fun closeSheet() {
        // The phone's Back, to the sheet's own window: the activity's would leave the Home.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        idle()
        until("the sheet stays") { !tagged("edit-home-sheet") }
    }

    /** TalkBack's action [label] on the row [slot] of Edit Home. */
    private fun talkBack(slot: String, label: String) {
        val actions = rule.onNodeWithTag("slot-$slot").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val action = actions.firstOrNull { it.label == label } ?: error("TalkBack offers no $label on $slot: ${actions.map { it.label }}")
        rule.runOnUiThread { action.action() }
        idle()
    }

    private companion object {
        const val PLACEHOLDER_ROW = "placeholder-row-"
        const val PLACEHOLDER_CARD = "home-placeholder-card"
        const val PLACEHOLDER_POSTER = "home-placeholder-poster"
        const val PLACEHOLDER_WIDE = "home-placeholder-wide"
        const val FEATURED_PLACEHOLDER = "featured-placeholder"
        const val PLACEHOLDER_TILE = "library-placeholder"

        /** A poster's width on the Home, and a wide card's. */
        const val POSTER_DP = 118
        const val WIDE_DP = 214
    }
}
