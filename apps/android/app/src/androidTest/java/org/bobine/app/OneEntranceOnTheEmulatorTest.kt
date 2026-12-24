package org.bobine.app

import android.app.UiAutomation
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.PeopleAndCollectionsOnTheEmulatorTest.Companion.PEOPLE_AND_COLLECTIONS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A page enters once, and Search takes the keyboard (#300), in the real app over the real Rust core
 * and a fake server inside the test (invented titles). A route held back by the test is a server
 * that answers late; the clock of the composition is stopped to look at the change frame by frame,
 * a screenshot of each step.
 */
class OneEntranceOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    @After
    fun restart() {
        rule.mainClock.autoAdvance = true
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun until(what: String, condition: () -> Boolean) = waitFor(what, 20_000, condition)

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    private fun bounds(tag: String) = rule.onAllNodes(hasTestTag(tag)).onFirst().fetchSemanticsNode().boundsInWindow

    private fun signIn(server: FakeServer) {
        until("the sign-in never showed") { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        until("the Home never showed") { shown("Continue watching") }
    }

    /** The composition's clock moved on by [ms], then the screen once the phone drew it. */
    private fun frameAfter(ms: Long, step: String): Bitmap {
        rule.mainClock.advanceTimeBy(ms)
        SystemClock.sleep(400)
        val shot = automation.takeScreenshot() ?: error("no screenshot of $step")
        save(shot, step)
        return shot
    }

    /** How far [a] and [b] differ inside [area]: the share of its pixels whose colour changed. */
    private fun changed(a: Bitmap, b: Bitmap, area: Rect): Float {
        val left = area.left.toInt().coerceAtLeast(0)
        val top = area.top.toInt().coerceAtLeast(0)
        val right = area.right.toInt().coerceAtMost(minOf(a.width, b.width))
        val bottom = area.bottom.toInt().coerceAtMost(minOf(a.height, b.height))
        var differ = 0
        var all = 0
        for (y in top until bottom step 2) {
            for (x in left until right step 2) {
                all++
                val p = a.getPixel(x, y)
                val q = b.getPixel(x, y)
                val far = maxOf(
                    abs(android.graphics.Color.red(p) - android.graphics.Color.red(q)),
                    abs(android.graphics.Color.green(p) - android.graphics.Color.green(q)),
                    abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(q)),
                )
                if (far > 12) differ++
            }
        }
        return if (all == 0) 0f else differ.toFloat() / all
    }

    /** The share of the pixels of [area] that are not the ground: what a placeholder draws there. */
    private fun drawn(shot: Bitmap, area: Rect): Float {
        val ground = android.graphics.Color.rgb(0x14, 0x12, 0x0F)
        val plain = Bitmap.createBitmap(shot.width, shot.height, Bitmap.Config.ARGB_8888).apply { eraseColor(ground) }
        return changed(shot, plain, area).also { plain.recycle() }
    }

    private fun keyboardShown(): Boolean {
        var up = false
        rule.runOnUiThread {
            up = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return up
    }

    private fun keyboardDown() {
        rule.runOnUiThread {
            val window = rule.activity.window
            WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        until("the keyboard does not go down") { !keyboardShown() && tagged("place-lists") }
    }

    private fun field() = rule.onNodeWithTag("search-field").fetchSemanticsNode().config

    private fun focused() = field().getOrNull(SemanticsProperties.Focused) == true

    private fun words() = field().getOrNull(SemanticsProperties.EditableText)?.text

    private fun selection() = field().getOrNull(SemanticsProperties.TextSelectionRange)

    /** Search, "harb" typed and found, the keyboard put away: the field keeps its input session. */
    private fun searchHarb() {
        rule.onNodeWithTag("place-search").performClick()
        until("a tap on Search does not open the keyboard") { tagged("search-field") && focused() && keyboardShown() }
        rule.onNodeWithTag("search-field").performTextInput("harb")
        until("the search finds nothing") { shown("Harbour Lights") }
        keyboardDown()
    }

    /** The field's input session as the keyboard sees it, on the main thread: null with none. */
    private fun connection(): InputConnection? = rule.activity.window.decorView.findFocus()?.onCreateInputConnection(EditorInfo())

    /**
     * Search tapped again; the moment the field answered it (its session says the words selected),
     * before the keyboard is there, the keyboard of the test does [then], as the phone's keyboard
     * does when it opens on a session kept from before (#317). The app's effects run on the test's
     * clock: it moves frame by frame, the session looked at between two frames.
     */
    private fun tapSearchThen(then: (View, InputConnection) -> Unit) {
        val tap = rule.onNodeWithTag("place-search").fetchSemanticsNode().config[SemanticsActions.OnClick].action
            ?: error("Search in the bar cannot be tapped")
        rule.runOnUiThread { tap() }
        var answered = false
        var frames = 0
        while (!answered) {
            assertTrue("a tap on Search does not select the words typed", frames++ < 120)
            rule.mainClock.advanceTimeByFrame()
            rule.runOnUiThread {
                val connection = connection()
                if (connection?.getSelectedText(0)?.toString() == "harb") {
                    val up = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    assertFalse("the keyboard is there before the field answered the tap", up)
                    then(rule.activity.window.decorView.findFocus(), connection)
                    answered = true
                }
            }
        }
    }

    /** A touch on [view] at ([x], [y]) in its window, on the main thread. */
    private fun touch(view: View, x: Float, y: Float) {
        val at = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to at, MotionEvent.ACTION_UP to at + 50)) {
            val event = MotionEvent.obtain(at, time, action, x, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    @Test
    fun the_content_takes_the_placeholders_place() {
        val gate = CountDownLatch(1)
        val titles = PEOPLE_AND_COLLECTIONS.getValue("/Items?PersonIds=*")
        val late: () -> Any? = {
            gate.await(60, TimeUnit.SECONDS)
            titles
        }
        FakeServer(ROUTES + PEOPLE_AND_COLLECTIONS + mapOf("/Items?PersonIds=*" to late)).use { server ->
            try {
                signIn(server)
                tap("The Quiet Harbour")
                until("the film's page never came") { shown("4K HDR10") }
                rule.onNodeWithTag("cast").performScrollTo()
                tap("Tomas Brell")
                until("the person's page shows no placeholder while its titles are on their way") { tagged("person-name") && tagged("placeholder") }
                // The page's slide, and the photo, are over.
                SystemClock.sleep(1_000)
                idle()
                val before = screenshot("person-placeholders")
                val name = bounds("person-name")
                val placeholderPoster = bounds("placeholder-poster")
                // The photo and the name, side by side.
                val photo = with(rule.density) { 112.dp.toPx() }
                val face = Rect(0f, name.center.y - photo / 2, name.right, name.center.y + photo / 2)

                rule.mainClock.autoAdvance = false
                gate.countDown()
                val until = SystemClock.uptimeMillis() + 20_000
                while (!tagged("person")) {
                    assertTrue("the person's titles never came", SystemClock.uptimeMillis() < until)
                    rule.mainClock.advanceTimeByFrame()
                    SystemClock.sleep(50)
                }
                // Frame by frame through the change: what the page knew stays where it was, at its
                // size, and does not blink; the titles come in.
                for (step in listOf(16L, 48L, 64L, 96L)) {
                    val shot = frameAfter(step, "person-${step}ms")
                    rule.onAllNodes(hasTestTag("person-name")).fetchSemanticsNodes().forEach { node ->
                        assertEquals("the name moves or grows ${step}ms into the change", name, node.boundsInWindow)
                    }
                    val blink = changed(before, shot, face)
                    assertTrue("the photo and the name blink ${step}ms into the change: ${(blink * 100).toInt()} % of them changed", blink < 0.02f)
                }
                rule.mainClock.autoAdvance = true
                until("the titles do not take the placeholders' place") { !tagged("placeholder") && shown("Northbound") }
                val after = screenshot("person-titles")
                // The first poster comes where its placeholder stood: nothing jumps.
                val poster = rule.onAllNodes(hasText("Northbound")).onFirst().fetchSemanticsNode().boundsInWindow
                assertEquals("the first poster comes lower or higher than its placeholder: $placeholderPoster, $poster", placeholderPoster.top, poster.top, 1f)
                assertTrue("the photo and the name are not those of before", changed(before, after, face) < 0.02f)
            } finally {
                gate.countDown()
            }
        }
    }

    @Test
    fun the_placeholders_have_the_shape_of_what_comes() {
        val gate = CountDownLatch(1)
        val detail = ROUTES.getValue("/Items/$HARBOUR")
        val late: () -> Any? = {
            gate.await(60, TimeUnit.SECONDS)
            detail
        }
        FakeServer(ROUTES + mapOf("/Items/$HARBOUR" to late)).use { server ->
            try {
                signIn(server)
                tap("The Quiet Harbour")
                until("the film's page shows no placeholder while it is on its way") { tagged("title-placeholder") && tagged("placeholder") }
                SystemClock.sleep(800)
                val before = screenshot("film-placeholders")
                val placeholder = bounds("title-placeholder")
                gate.countDown()
                until("the film's page never came") { shown("4K HDR10") }
                screenshotAfter("film", before)
                val header = bounds("title-header")
                assertEquals("the placeholder's top is not the page's: $placeholder, $header", header.top, placeholder.top, 1f)
                assertEquals("the placeholder's top is not the page's: $placeholder, $header", header.height, placeholder.height, 1f)
            } finally {
                gate.countDown()
            }
        }
    }

    @Test
    fun data_that_comes_at_once_shows_no_placeholder() {
        val gate = CountDownLatch(1)
        val detail = ROUTES.getValue("/Items/$HARBOUR")
        val late: () -> Any? = {
            gate.await(60, TimeUnit.SECONDS)
            detail
        }
        FakeServer(ROUTES + mapOf("/Items/$HARBOUR" to late)).use { server ->
            try {
                signIn(server)
                SystemClock.sleep(1_000)
                val bar = bounds("places")
                rule.mainClock.autoAdvance = false
                tap("The Quiet Harbour")
                // The page slid in (320 ms), its film not there yet: the page waits, nothing drawn.
                val waiting = frameAfter(352, "film-waiting")
                val lower = Rect(0f, waiting.height * 0.5f, waiting.width.toFloat(), bar.top - 1f)
                val drawn = drawn(waiting, lower)
                assertTrue("placeholders show before the page waited: ${(drawn * 100).toInt()} % of its lower half drawn", drawn < 0.01f)
                gate.countDown()
                SystemClock.sleep(2_000)
                rule.mainClock.autoAdvance = true
                until("the film's page never came") { shown("4K HDR10") }
                assertFalse("a placeholder stays under the film", tagged("placeholder"))
                screenshot("film")
            } finally {
                gate.countDown()
            }
        }
    }

    @Test
    fun a_tap_on_search_focuses_the_field_and_opens_the_keyboard() {
        FakeServer(ROUTES).use { server ->
            signIn(server)
            rule.onNodeWithTag("place-search").performClick()
            until("a tap on Search does not focus its field") { tagged("search-field") && focused() }
            until("a tap on Search does not open the keyboard") { keyboardShown() }
            rule.onNodeWithTag("search-field").performTextInput("harb")
            until("the search finds nothing") { shown("Harbour Lights") }
            keyboardDown()

            // Search already shown: the field again, the words typed selected.
            rule.onNodeWithTag("place-search").performClick()
            until("a tap on Search, shown, does not open the keyboard") { keyboardShown() && focused() }
            until("the words typed are not selected") { field().getOrNull(SemanticsProperties.TextSelectionRange) == TextRange(0, 4) }
            assertEquals("the words typed are lost", "harb", field().getOrNull(SemanticsProperties.EditableText)?.text)
            SystemClock.sleep(800)
            screenshot("search-again")
            keyboardDown()

            // From another place.
            rule.onNodeWithTag("place-home").performClick()
            until("the Home never came back") { shown("Continue watching") }
            rule.onNodeWithTag("place-search").performClick()
            until("a tap on Search from the Home does not open the keyboard") { tagged("search-field") && focused() && keyboardShown() }
            until("the words typed are not selected") { field().getOrNull(SemanticsProperties.TextSelectionRange) == TextRange(0, 4) }
            assertTrue("the results are gone", shown("Harbour Lights"))
            SystemClock.sleep(800)
            screenshot("search-from-home")
        }
    }

    @Test
    fun the_words_stay_selected_whatever_the_keyboard_does_as_it_opens() {
        FakeServer(ROUTES).use { server ->
            signIn(server)
            searchHarb()
            // The keyboard, opening, takes the word back as the one being typed, the cursor at its end.
            tapSearchThen { _, keyboard ->
                keyboard.setComposingRegion(0, 4)
                keyboard.setSelection(4, 4)
            }
            until("the keyboard does not open") { keyboardShown() && focused() }
            SystemClock.sleep(800)
            idle()
            assertEquals("the words typed are not selected", TextRange(0, 4), selection())
            assertEquals("the words typed are lost", "harb", words())
            rule.onNodeWithTag("search-field").performTextInput("q")
            until("a letter typed does not replace the words") { words() == "q" }
            SystemClock.sleep(800)
            screenshot("letter-typed")
        }
    }

    @Test
    fun what_the_viewer_does_as_the_keyboard_opens_wins() {
        FakeServer(ROUTES).use { server ->
            signIn(server)
            searchHarb()

            // A letter typed before the keyboard is there, then the keyboard's own idea of the field.
            tapSearchThen { _, keyboard ->
                keyboard.commitText("q", 1)
                keyboard.setComposingRegion(0, 1)
                keyboard.setSelection(1, 1)
            }
            until("the keyboard does not open") { keyboardShown() }
            SystemClock.sleep(800)
            idle()
            assertEquals("the letter typed is undone", "q", words())
            assertEquals("the letter typed is selected again", TextRange(1), selection())

            rule.onNodeWithTag("search-field").performTextClearance()
            rule.onNodeWithTag("search-field").performTextInput("harb")
            until("the search finds nothing") { shown("Harbour Lights") }
            keyboardDown()

            // The cursor put after the word by a touch before the keyboard is there, then the
            // keyboard takes the word back as the one being typed: the cursor stays where the
            // viewer put it, the words not selected again.
            val field = bounds("search-field")
            tapSearchThen { view, _ -> touch(view, field.left + field.width * 0.6f, field.center.y) }
            // The touch's gesture runs on the test's clock too: frame by frame until it moved the cursor.
            var moved = false
            var frames = 0
            while (!moved) {
                assertTrue("a touch on the field does not move the cursor", frames++ < 60)
                rule.mainClock.advanceTimeByFrame()
                rule.runOnUiThread {
                    val keyboard = connection() ?: error("the field has no input session")
                    if (keyboard.getSelectedText(0) == null) {
                        val up = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
                        assertFalse("the keyboard is there before the touch was answered", up)
                        keyboard.setComposingRegion(0, 4)
                        moved = true
                    }
                }
            }
            until("the keyboard does not open") { keyboardShown() }
            SystemClock.sleep(800)
            idle()
            assertEquals("the cursor the viewer moved is undone", TextRange(4), selection())

            // The keyboard up, the cursor moved: nothing selects the words again.
            rule.runOnUiThread { connection()?.setSelection(2, 2) ?: error("the field has no input session") }
            SystemClock.sleep(800)
            idle()
            assertEquals("the words are selected again later", TextRange(2), selection())
            assertEquals("the words typed are lost", "harb", words())
            screenshot("cursor-moved")
        }
    }

    @Test
    fun back_from_a_title_found_leaves_the_keyboard_closed() {
        FakeServer(ROUTES).use { server ->
            signIn(server)
            rule.onNodeWithTag("place-search").performClick()
            until("the search never showed") { tagged("search-field") }
            rule.onNodeWithTag("search-field").performTextInput("harb")
            until("the search finds nothing") { shown("The Quiet Harbour") }
            keyboardDown()
            tap("The Quiet Harbour")
            until("the film's page never came") { shown("4K HDR10") }
            back()
            until("Back does not go to the results") { shown("Harbour Lights") }
            SystemClock.sleep(1_000)
            idle()
            assertFalse("Back from a title opens the keyboard", keyboardShown())
            assertFalse("Back from a title focuses the field", focused())
            screenshot("results")

            automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
            until("the screen does not turn") { rule.activity.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE }
            SystemClock.sleep(1_000)
            idle()
            assertFalse("a turn of the screen opens the keyboard", keyboardShown())
            assertTrue("a turn of the screen loses the results", shown("Harbour Lights"))
            screenshot("results-landscape")
        }
    }
}
