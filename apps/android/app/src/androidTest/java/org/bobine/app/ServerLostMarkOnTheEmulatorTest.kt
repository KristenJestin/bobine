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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mark of a page with no server (#346): waiting above "Connecting to the server…", lost under
 * "The server cannot be reached", back with Try again. The page is the app's own, alone on the
 * screen; a test that shows the movement turns the animations on and drives the clock by hand.
 */
class ServerLostMarkOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    @After
    fun still() {
        rule.runOnUiThread { rule.activity.setContent {} }
        rule.mainClock.advanceTimeByFrame()
        StartLogo.animations = { false }
        rule.mainClock.autoAdvance = true
    }

    private fun show(asking: MutableState<Boolean>, fontScale: Float? = null, width: Int? = null) {
        rule.runOnUiThread {
            rule.activity.setContent {
                val density = LocalDensity.current
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink)) {
                        Box(if (width != null) Modifier.width(width.dp).fillMaxHeight() else Modifier.fillMaxSize()) {
                            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
                                Unreachable(asking.value, onRetry = { asking.value = true }, onDownloads = {})
                            }
                        }
                    }
                }
            }
        }
    }

    private fun bounds(tag: String): Rect = rule.onAllNodes(hasTestTag(tag)).onFirst().fetchSemanticsNode().boundsInWindow

    private fun textBounds(text: String): Rect = rule.onAllNodes(hasText(text, substring = true)).onFirst().fetchSemanticsNode().boundsInWindow

    /** The clock moved on by [ms], then the screen once the phone drew it. */
    private fun frameAfter(ms: Long, step: String): Bitmap {
        if (ms > 0) rule.mainClock.advanceTimeBy(ms)
        SystemClock.sleep(400)
        return (automation.takeScreenshot() ?: error("no screenshot of $step")).also { save(it, step) }
    }

    /** Whether a pixel of [area] changed from [a] to [b]. */
    private fun differ(a: Bitmap, b: Bitmap, area: Rect): Boolean {
        for (y in area.top.toInt().coerceAtLeast(0) until area.bottom.toInt().coerceAtMost(minOf(a.height, b.height))) {
            for (x in area.left.toInt().coerceAtLeast(0) until area.right.toInt().coerceAtMost(minOf(a.width, b.width))) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) return true
            }
        }
        return false
    }

    @Test
    fun the_start_with_a_server_slow_to_answer_shows_the_mark_waiting_above_its_words() {
        show(mutableStateOf(true))
        waitFor("no mark above the words", 10_000) { tagged("unreachable-mark") }
        SystemClock.sleep(800)
        screenshot("connecting")
        val mark = bounds("unreachable-mark")
        val words = textBounds("Connecting to the server…")
        assertTrue("the mark is not above the words: $mark, $words", mark.bottom <= words.top + 0.5f)
        assertTrue("the mark is not 56 dp: $mark", kotlin.math.abs(mark.width - with(rule.density) { 56.dp.toPx() }) < 1f)
        val said = rule.onNodeWithTag("unreachable-mark", useUnmergedTree = true).fetchSemanticsNode().config
        assertTrue("the mark says something", said.getOrNull(SemanticsProperties.ContentDescription) == null && said.getOrNull(SemanticsProperties.Text) == null)
    }

    @Test
    fun no_server_the_ball_falls_and_swings_then_try_again_brings_it_back() {
        StartLogo.animations = { true }
        rule.mainClock.autoAdvance = false
        val asking = mutableStateOf(false)
        show(asking)
        val until = SystemClock.uptimeMillis() + 20_000
        while (!tagged("unreachable-mark")) {
            assertTrue("no mark on the page", SystemClock.uptimeMillis() < until)
            rule.mainClock.advanceTimeByFrame()
            SystemClock.sleep(50)
        }
        val mark = bounds("unreachable-mark")
        // The arc empties, the ball falls and swings, less and less, then hangs still.
        val falling = frameAfter(100, "falling")
        val swinging = frameAfter(500, "swinging")
        val later = frameAfter(700, "swinging-less")
        assertTrue("the mark does not move once the server is lost", differ(falling, swinging, mark) && differ(swinging, later, mark))
        val still = frameAfter(3_000, "still")
        val stillLater = frameAfter(1_000, "still-later")
        assertFalse("the ball never stops swinging", differ(still, stillLater, mark))
        // Try again: the ball climbs back, then it waits.
        rule.runOnUiThread { asking.value = true }
        val climbing = frameAfter(250, "climbing")
        val waiting = frameAfter(600, "waiting")
        assertTrue("Try again brings nothing back", differ(stillLater, climbing, mark) && differ(climbing, waiting, mark))
    }

    @Test
    fun with_the_animations_off_the_lost_mark_is_still_and_reads() {
        show(mutableStateOf(false))
        waitFor("no mark on the page", 10_000) { tagged("unreachable-mark") }
        SystemClock.sleep(800)
        val first = screenshot("lost-still")
        SystemClock.sleep(1_000)
        val second = screenshot("lost-still-later")
        assertFalse("the mark moves with the animations off", differ(first, second, bounds("unreachable-mark")))
    }

    @Test
    fun the_page_with_no_server_is_whole_on_a_narrow_phone_with_the_largest_font() {
        show(mutableStateOf(false), fontScale = LARGEST_FONT, width = NARROW)
        waitFor("no Try again", 10_000) { tagged("unreachable-retry") }
        SystemClock.sleep(800)
        screenshot("narrow-largest-font")
        val width = with(rule.density) { NARROW.dp.toPx() }
        listOf(bounds("unreachable-mark"), textBounds("The server cannot be reached."), bounds("unreachable-retry"), bounds("unreachable-downloads")).forEach {
            assertTrue("cut: $it in $width", it.left >= 0f && it.right <= width + 0.5f && it.width > 1f)
        }
        val window = rule.onNodeWithTag("unreachable").fetchSemanticsNode().boundsInWindow
        assertTrue("Downloads falls off the page: ${bounds("unreachable-downloads")} in $window", bounds("unreachable-downloads").bottom <= window.bottom + 0.5f)
    }

    private companion object {
        const val NARROW = 360
        const val LARGEST_FONT = 2f
    }
}
