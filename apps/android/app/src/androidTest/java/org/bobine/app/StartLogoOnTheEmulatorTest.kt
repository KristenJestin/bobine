package org.bobine.app

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

/**
 * The logo of the start (#313), in the real app over the real Rust core and a fake server inside
 * the test (invented titles). The activity the rule starts is a start from the icon (the launcher's
 * intent); the logo plays only with the phone's animations on, which [EmulatorTest] turns off for
 * every other test. The composition's clock is stopped to look at it moment by moment.
 */
abstract class StartLogoTest(private val animations: Boolean) : EmulatorTest() {
    init {
        StartLogo.animations = { animations }
    }

    /** The composition's clock when the test starts: the logo's first frame comes just after. */
    private var started = 0L

    @After
    fun restart() {
        rule.mainClock.autoAdvance = true
    }

    /** The clock stopped: what a test does first, before the logo goes on. */
    fun stopTheClock() {
        rule.mainClock.autoAdvance = false
        started = rule.mainClock.currentTime
    }

    fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /**
     * The clock stopped, the app's answers from its other threads let in frame by frame until
     * [condition]: the server's answers take real time, the clock only a frame each.
     */
    fun pumpUntil(what: String, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 20_000
        while (!condition()) {
            if (SystemClock.uptimeMillis() > until) {
                screenshot("timeout")
                throw AssertionError("$what; ${screenSays()}")
            }
            SystemClock.sleep(50)
            rule.mainClock.advanceTimeByFrame()
        }
    }

    /** The clock moved on to [ms] after the logo started (if it is not past it), then the screen once drawn. */
    fun at(ms: Long, step: String): Bitmap {
        val ahead = started + ms - rule.mainClock.currentTime
        if (ahead > 0) rule.mainClock.advanceTimeBy(ahead)
        SystemClock.sleep(400)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: error("no screenshot of $step")
        save(shot, step)
        return shot
    }

    /** The page's own mark, where it is. */
    fun mark(): Rect = rule.onAllNodes(hasContentDescription("Bobine")).onFirst().fetchSemanticsNode().boundsInWindow

    /** How many pixels of the mark's red arc [shot] has inside [area], the whole screen by default. */
    fun red(shot: Bitmap, area: Rect? = null): Int {
        val pixels = inked(shot) { r, g, b -> abs(r - 0xF4) < 40 && abs(g - 0x52) < 40 && abs(b - 0x46) < 40 }
        if (area == null) return pixels.pixels
        var count = 0
        for (y in area.top.toInt().coerceAtLeast(0) until area.bottom.toInt().coerceAtMost(shot.height)) {
            for (x in area.left.toInt().coerceAtLeast(0) until area.right.toInt().coerceAtMost(shot.width)) {
                val p = shot.getPixel(x, y)
                if (abs(Color.red(p) - 0xF4) < 40 && abs(Color.green(p) - 0x52) < 40 && abs(Color.blue(p) - 0x46) < 40) count++
            }
        }
        return count
    }

    /** The band at the top of the screen, down to just under the page's mark: the mark, the page's name, its menu. */
    fun top(shot: Bitmap, mark: Rect) = Rect(0f, 0f, shot.width.toFloat(), mark.bottom + mark.height)

    /** The same, give or take [share]. */
    fun near(a: Int, b: Int, share: Float = 0.2f) = abs(a - b) <= maxOf(a, b) * share
}

/** Signed in before the activity starts, so that its start goes past the sign-in to the Home. */
class SignedInBeforeTheStart : ExternalResource() {
    private var server: FakeServer? = null

    override fun before() {
        val started = FakeServer(ROUTES)
        server = started
        Phone.open(InstrumentationRegistry.getInstrumentation().targetContext).signIn(started.address, USER, PASSWORD)
    }

    // After the test's own end, which signs out on this server.
    override fun after() {
        server?.close()
    }
}

class StartLogoOnTheEmulatorTest : StartLogoTest(animations = true) {
    @get:Rule(order = Int.MIN_VALUE)
    val signedIn = SignedInBeforeTheStart()

    @Test
    fun the_logo_draws_itself_then_takes_its_place_on_the_home() {
        stopTheClock()
        at(0, "0ms")
        assertTrue("the logo does not play at a start from the icon", tagged("start-logo"))
        pumpUntil("the Home never came under the logo") { shown("Continue watching") }
        at(300, "300ms")
        at(600, "600ms")
        at(900, "900ms")
        at(1100, "1100ms")
        val mark = mark()
        val landed = at(1250, "1250ms")
        assertTrue("the logo is gone before its end", tagged("start-logo"))
        val end = at(1400, "end")
        assertFalse("the logo is still there after its end", tagged("start-logo"))
        val inMark = red(end, mark)
        assertTrue("the Home's mark does not show at its place at the end", inMark > 0)
        assertTrue("the logo did not land on the Home's mark: ${red(landed, mark)} red pixels there, $inMark after", near(red(landed, mark), inMark))
        val band = red(end, top(end, mark))

        // The Home as without the logo: the activity rebuilt does not play it.
        rule.mainClock.autoAdvance = true
        rule.activityRule.scenario.recreate()
        waitFor("the Home never came again", 20_000) { shown("Continue watching") }
        val without = screenshot("without-logo")
        assertFalse("the logo plays again in an activity rebuilt", tagged("start-logo"))
        assertTrue("the top of the Home is not the same as without the logo: $band red pixels against ${red(without, top(without, mark()))}", near(band, red(without, top(without, mark()))))
    }

    @Test
    fun a_tap_skips_the_logo_and_opens_nothing() {
        stopTheClock()
        assertTrue("the logo does not play at a start from the icon", tagged("start-logo"))
        pumpUntil("the Home never came under the logo") { shown("Continue watching") && tagged("menu") }
        at(400, "playing")
        assertTrue("the logo is not playing", tagged("start-logo"))
        // On the menu under the logo.
        val menu = rule.onAllNodes(hasTestTag("menu")).onFirst().fetchSemanticsNode().boundsInRoot
        rule.onRoot().performTouchInput { click(menu.center) }
        rule.mainClock.advanceTimeBy(100)
        val skipped = at(500, "skipped")
        assertFalse("the tap did not skip the logo", tagged("start-logo"))
        assertFalse("the tap opened the menu under the logo", tagged("menu-downloads"))
        assertTrue("the Home's mark does not show once skipped", red(skipped, mark()) > 0)
    }

    @Test
    fun coming_back_to_the_app_shows_no_logo() {
        stopTheClock()
        assertTrue("the logo does not play at a start from the icon", tagged("start-logo"))
        pumpUntil("the Home never came under the logo") { shown("Continue watching") }
        at(1500, "started")
        assertFalse("the logo is still there after its end", tagged("start-logo"))
        rule.mainClock.autoAdvance = true

        // Left for another app, then back.
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        idle()
        assertFalse("the logo plays when the app comes back", tagged("start-logo"))
        screenshot("back")

        // Rebuilt by the system.
        rule.activityRule.scenario.recreate()
        waitFor("the Home never came again", 20_000) { shown("Continue watching") }
        assertFalse("the logo plays in an activity rebuilt", tagged("start-logo"))
        screenshot("rebuilt")
    }
}

class StartLogoAtTheSignInOnTheEmulatorTest : StartLogoTest(animations = true) {
    @Test
    fun the_logo_lands_on_the_sign_in_when_nobody_is_signed_in() {
        stopTheClock()
        at(0, "0ms")
        assertTrue("the logo does not play at a start from the icon", tagged("start-logo"))
        pumpUntil("the sign-in never came under the logo") { tagged("address") }
        at(600, "600ms")
        at(1000, "1000ms")
        val mark = mark()
        val landed = at(1250, "1250ms")
        val end = at(1400, "end")
        assertFalse("the logo is still there after its end", tagged("start-logo"))
        val inMark = red(end, mark)
        assertTrue("the sign-in's mark does not show at its place at the end", inMark > 0)
        assertTrue("the logo did not land on the sign-in's mark: ${red(landed, mark)} red pixels there, $inMark after", near(red(landed, mark), inMark))
        // One mark only.
        assertTrue("more than one mark at the end: ${red(end)} red pixels, $inMark in the mark", near(red(end), inMark))
    }
}

class NoStartLogoOnTheEmulatorTest : StartLogoTest(animations = false) {
    @get:Rule(order = Int.MIN_VALUE)
    val signedIn = SignedInBeforeTheStart()

    @Test
    fun without_animations_the_home_is_there_at_once() {
        stopTheClock()
        assertFalse("the logo plays with the phone's animations off", tagged("start-logo"))
        pumpUntil("the Home never came") { shown("Continue watching") }
        assertFalse("the logo plays with the phone's animations off", tagged("start-logo"))
        // The page's own fade in, as without the logo, then its mark.
        rule.mainClock.autoAdvance = true
        idle()
        SystemClock.sleep(600)
        val shot = screenshot("home")
        assertTrue("the Home's mark does not show at once", red(shot, mark()) > 0)
    }
}
