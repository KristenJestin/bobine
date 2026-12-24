package org.bobine.app

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's mark (#345), its screens fed a state the test sets and the clock moved by hand (no
 * test waits for the screen to be idle while a mark moves). The picture is a `SurfaceView` painted
 * in one colour, as mpv's: the opening circle must show it through its hole.
 */
class PlayerReelOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** The phone's animations on, and the clock moved by hand. */
    private fun moving() {
        StartLogo.animations = { true }
        rule.mainClock.autoAdvance = false
    }

    @After
    fun still() {
        StartLogo.animations = { false }
        rule.mainClock.autoAdvance = true
    }

    private fun show(content: @Composable BoxScope.() -> Unit) {
        rule.runOnUiThread { rule.activity.setContent { BobineTheme { Box(Modifier.fillMaxSize()) { content() } } } }
        rule.mainClock.advanceTimeByFrame()
    }

    /** [ms] later on the screen's clock, the screen drawn; kept as [step] when given. */
    private fun after(ms: Long, step: String? = null): Bitmap? {
        rule.mainClock.advanceTimeBy(ms)
        SystemClock.sleep(400)
        return step?.let { name -> (automation.takeScreenshot() ?: error("no screenshot of $name")).also { save(it, name) } }
    }

    private fun set(change: () -> Unit) {
        rule.runOnUiThread(change)
        rule.mainClock.advanceTimeByFrame()
    }

    /** The screen now, kept as [step], with the clock moving by itself. */
    private fun shot(step: String) {
        idle()
        SystemClock.sleep(400)
        save(automation.takeScreenshot() ?: error("no screenshot of $step"), step)
    }

    /** A node tagged [tag], inside a button too (a button merges what it holds). */
    private fun inside(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun described(text: String) = runCatching { rule.onNodeWithContentDescription(text).assertExists() }.isSuccess

    @Test
    fun a_film_that_opens_slowly_lights_its_holes_as_the_steps_come_then_the_circle_opens_on_the_film() {
        moving()
        var steps by mutableIntStateOf(1)
        var opened by mutableStateOf(false)
        var taps = 0
        show {
            Picture(Modifier.pointerInput(Unit) { detectTapGestures { taps++ } })
            OpeningCover(opened = opened, steps = steps, title = "Tidewater", onBack = {})
        }
        after(100)
        assertFalse("the mark shows before 400 ms", tagged("opening-mark"))
        assertTrue("the opening is not black", tagged("player-loading"))
        after(400, "step-1")
        assertTrue("no mark past 400 ms", tagged("opening-mark"))
        assertTrue("a screen reader does not hear the title", described("Loading, Tidewater"))
        set { steps = 2 }
        after(1_200, "step-2")
        set { opened = true }
        after(150, "step-3")
        assertTrue("the circle does not open", tagged("opening-circle"))
        // The film already plays under it: half way through, its middle shows through the hole.
        val half = after(400, "circle-half")!!
        assertEquals("the picture does not show through the circle", PICTURE, pixel(half, half.width / 2, half.height / 2))
        // The cover, or the ring growing out of the screen, still hides the picture there.
        assertNotEquals("the circle is open to the edges already", PICTURE, pixel(half, EDGE, half.height / 6))
        rule.onRoot().performTouchInput { click(center) }
        after(50)
        assertEquals("a tap during the circle does not reach the picture", 1, taps)
        after(800)
        assertFalse("the circle is still there", tagged("opening-circle") || tagged("player-loading"))
        val open = after(0, "film")!!
        assertEquals("the film is not whole", PICTURE, pixel(open, EDGE, open.height / 6))
    }

    @Test
    fun a_stream_opening_again_is_covered_from_its_first_frame() {
        moving()
        var opening by mutableStateOf(true)
        show {
            Picture()
            PlayerCover(opening = opening, loaded = false, title = "Tidewater", onBack = {}, small = false, markAtOnce = false)
        }
        after(600)
        set { opening = false }
        val shown = after(1_200, "shown")!!
        assertEquals("the film does not show", PICTURE, pixel(shown, shown.width / 2, shown.height / 2))
        // The film goes on with another mpv: its surface is covered from the very first frame.
        rule.runOnUiThread { opening = true }
        rule.mainClock.advanceTimeByFrame()
        SystemClock.sleep(400)
        val again = (automation.takeScreenshot() ?: error("no screenshot")).also { save(it, "opening-again") }
        assertEquals("mpv's surface shows bare as the stream opens again", BLACK, pixel(again, again.width / 2, again.height / 2))
    }

    @Test
    fun a_film_that_opens_fast_shows_no_mark() {
        moving()
        var opened by mutableStateOf(false)
        show {
            Picture()
            OpeningCover(opened = opened, steps = 1, title = "Tidewater", onBack = {})
        }
        after(300)
        set { opened = true }
        repeat(6) {
            after(100)
            assertFalse("a mark flashes", tagged("opening-mark") || tagged("opening-circle"))
        }
    }

    @Test
    fun back_while_it_loads_leaves_the_player() {
        var backs = 0
        show { OpeningCover(opened = false, steps = 1, title = "Tidewater", onBack = { backs++ }) }
        rule.onNodeWithContentDescription("Back").performClick()
        idle()
        assertEquals(1, backs)
    }

    @Test
    fun mpv_waiting_for_its_cache_shows_the_mark_with_its_filling_then_it_goes() {
        moving()
        var buffering by mutableStateOf(false)
        var percent by mutableLongStateOf(0L)
        show {
            Picture()
            rememberNetworkWait(buffering, percent, allowed = true)?.let { NetworkWaitMark(it, inButton = false, small = false) }
        }
        // A seek that ends within 400 ms shows nothing.
        set { buffering = true }
        after(300)
        set { buffering = false }
        after(500)
        assertFalse("a short seek shows the network wait", tagged("network-wait"))

        set { buffering = true }
        after(300)
        assertFalse("the mark shows before 400 ms", tagged("network-mark"))
        after(200)
        assertTrue("no mark past 400 ms", tagged("network-mark"))
        set { percent = 60 }
        after(400, "network-wait")
        assertTrue("a screen reader does not hear the wait", described("Waiting for the network"))
        set { percent = 20 }
        after(100)
        set { buffering = false }
        after(150, "network-going-on")
        assertTrue("the mark is gone before its holes jumped", tagged("network-mark"))
        after(700)
        assertFalse("the mark stays once the film goes on", tagged("network-wait"))
    }

    @Test
    fun with_the_controls_shown_the_middle_button_carries_the_mark_and_pauses() {
        moving()
        var buffering by mutableStateOf(false)
        var pauses = 0
        show {
            Picture()
            val waiting = rememberNetworkWait(buffering, 35, allowed = true)
            waiting?.let { NetworkWaitMark(it, inButton = true, small = false) }
            Box(Modifier.align(Alignment.Center)) { PlayPause(paused = false, waiting = waiting?.pose) { pauses++ } }
        }
        set { buffering = true }
        after(500, "network-wait-controls")
        assertTrue("the middle button does not carry the mark", inside("play-pause-mark"))
        assertFalse("a second mark at the middle", tagged("network-mark"))
        rule.onNodeWithTag("play-pause").performClick()
        after(50)
        assertEquals("the middle button does not pause", 1, pauses)
    }

    @Test
    fun a_change_of_quality_shows_the_mark_over_the_last_picture() {
        moving()
        show {
            Picture()
            QualityMark()
        }
        val shot = after(700, "quality")!!
        assertEquals("the last picture is not under the mark", PICTURE, pixel(shot, EDGE, shot.height / 6))
        assertTrue(tagged("quality-changing"))
    }

    @Test
    fun the_server_lost_the_ball_falls_and_try_again_opens_the_film_again() {
        moving()
        var retries = 0
        show { PlayerError(UNREACHABLE, onBack = {}, onRetry = { retries++ }) }
        after(300, "server-lost-falling")
        assertTrue("the server lost shows no mark", tagged("lost-mark"))
        after(4_000, "server-lost")
        rule.onNodeWithTag("error-retry").performClick()
        after(50)
        assertEquals(1, retries)
    }

    @Test
    fun the_other_errors_have_no_mark() {
        show { PlayerError(STOPPED, onBack = {}) }
        idle()
        assertFalse(tagged("lost-mark"))
    }

    @Test
    fun the_next_episode_counted_down_empties_the_mark_and_the_cross_stops_it() {
        var share by mutableFloatStateOf(1f)
        var dismissed = 0
        show {
            Picture()
            Offer("Next: S1 · E2 · Bell Tower in 6", Modifier.align(Alignment.BottomEnd), onDismiss = { dismissed++ }, mark = { countdownPose(share) }) {}
        }
        set { share = 0.6f }
        idle()
        assertTrue("the countdown has no mark", inside("offer-mark"))
        shot("countdown")
        rule.onNodeWithTag("offer-dismiss").performClick()
        idle()
        assertEquals(1, dismissed)
    }

    @Test
    fun with_the_animations_off_nothing_turns_and_each_state_still_reads() {
        var opened by mutableStateOf(false)
        show {
            Picture()
            OpeningCover(opened = opened, steps = 2, title = "Tidewater", onBack = {})
            rememberNetworkWait(true, 50, allowed = true)?.let { NetworkWaitMark(it, inButton = false, small = false) }
        }
        // Idle while shown: nothing moves frame after frame.
        idle()
        // The marks come after 400 ms on the test's clock, which a real sleep does not move.
        rule.mainClock.advanceTimeBy(600)
        idle()
        assertTrue("the steps do not show", tagged("opening-mark"))
        assertTrue("the filling does not show", tagged("network-mark"))
        shot("still")
        set { opened = true }
        idle()
        assertFalse("the circle opens with the animations off", tagged("opening-circle"))
    }

    @Test
    fun in_the_small_window_the_mark_shows_alone_opening_and_waiting() {
        show {
            Box(Modifier.size(200.dp, 112.dp)) {
                Picture()
                OpeningCover(opened = false, steps = 1, title = "Tidewater", onBack = {}, small = true)
            }
            Box(Modifier.align(Alignment.BottomEnd).size(200.dp, 112.dp)) {
                Picture()
                rememberNetworkWait(true, 50, allowed = true)?.let { NetworkWaitMark(it, inButton = false, small = true) }
            }
        }
        // The marks come after 400 ms on the test's clock, which a real sleep does not move.
        rule.mainClock.advanceTimeBy(600)
        idle()
        assertTrue(tagged("opening-mark"))
        assertTrue(tagged("network-mark"))
        assertFalse("the small window has a way back", described("Back"))
        assertTrue("the small window says the title", described("Loading"))
        val size = rule.onNodeWithTag("opening-mark").fetchSemanticsNode().size.width
        assertEquals("the mark does not fit the small window", (112 * 0.4f * rule.density.density).toInt().toFloat(), size.toFloat(), 2f)
        shot("small-window")
    }

    /** A colour mpv's surface would show, in a `SurfaceView` as the player has it. */
    @Composable
    private fun Picture(modifier: Modifier = Modifier) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = paint(holder)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = paint(holder)
                        override fun surfaceDestroyed(holder: SurfaceHolder) {}
                    })
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        Box(modifier.fillMaxSize())
    }

    private fun paint(holder: SurfaceHolder) {
        val canvas = holder.lockCanvas() ?: return
        canvas.drawColor(PICTURE)
        holder.unlockCanvasAndPost(canvas)
    }

    /** The pixel at [x], [y], its colour rounded so that a screenshot's compression does not count. */
    private fun pixel(shot: Bitmap, x: Int, y: Int): Int {
        val p = shot.copy(Bitmap.Config.ARGB_8888, false).getPixel(x, y)
        val near = { a: Int, b: Int -> kotlin.math.abs(a - b) <= 6 }
        val r = android.graphics.Color.red(p)
        val g = android.graphics.Color.green(p)
        val b = android.graphics.Color.blue(p)
        return when {
            near(r, 0x40) && near(g, 0xC0) && near(b, 0xC0) -> PICTURE
            r < 8 && g < 8 && b < 8 -> BLACK
            else -> p
        }
    }

    private companion object {
        const val PICTURE = 0xFF40C0C0.toInt()
        const val BLACK = 0xFF000000.toInt()

        /** Away from the screen's left edge, where nothing of the system draws. */
        const val EDGE = 20
    }
}
