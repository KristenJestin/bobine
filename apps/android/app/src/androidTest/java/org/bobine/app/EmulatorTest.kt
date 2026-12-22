package org.bobine.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileNotFoundException
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.rules.TestName

/**
 * What every emulator test shares: the real app (`MainActivity`, libmpv), the films `emulator.sh`
 * generates, screenshots of the whole screen, and where a subtitle is on them.
 *
 * Screenshots are the device's own (`UiAutomation.takeScreenshot`): mpv draws into a `SurfaceView`,
 * which Compose's `captureToImage` does not see. Each is kept as
 * `screens/<test>-<step>.png` in the app's external files, which `emulator.sh` pulls into the
 * run's artefact `android-screens`.
 */
abstract class EmulatorTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val test = TestName()

    /** Each test starts with the player's defaults: the app keeps the fit mode a test leaves. */
    @Before
    fun forgetThePlayerSettings() {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** The next test starts signed out, as a phone just installed: the token is forgotten. */
    @After
    fun signOut() {
        val core = rule.activity.core
        thread { runCatching { core.signOut() } }.join()
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /**
     * A film of the test APK's assets (`build/emulator-media`), copied into the app's own folder
     * and opened as a picked one is: the system picker is not driven.
     */
    fun openFilm(asset: String) {
        val file = File(instrumentation.targetContext.cacheDir, asset)
        val input = try {
            instrumentation.context.assets.open(asset)
        } catch (e: FileNotFoundException) {
            fail("$asset is not in the test APK: apps/android/emulator.sh generates it")
            return
        }
        input.use { from -> file.outputStream().use { from.copyTo(it) } }
        rule.runOnUiThread { rule.activity.setContent { BobineTheme { App(rule.activity.core, start = Uri.fromFile(file)) } } }
        rule.waitForIdle()
    }

    /** The screen now, kept as `screens/<test>-<step>.png`. */
    fun screenshot(step: String): Bitmap {
        rule.waitForIdle()
        val shot = instrumentation.uiAutomation.takeScreenshot() ?: error("no screenshot of $step")
        keep(shot, step)
        return shot
    }

    /**
     * The screen once it no longer shows [before] (the last step's screenshot), kept as
     * `screens/<test>-<step>.png`: a page found in the semantics tree may not be drawn yet.
     */
    fun screenshotAfter(step: String, before: Bitmap, timeoutMs: Long = 10_000): Bitmap {
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            rule.waitForIdle()
            val shot = instrumentation.uiAutomation.takeScreenshot()
            if (shot != null && (!shot.sameAs(before) || SystemClock.uptimeMillis() > until)) {
                // Let the page's own animations end before it is kept.
                SystemClock.sleep(600)
                return screenshot(step)
            }
            SystemClock.sleep(200)
        }
    }

    /** Waits until a subtitle in [paint] is on the screen: the film plays, its subtitle shown. */
    fun waitForSubtitle(paint: SubtitleInk, step: String, timeoutMs: Long = 60_000): Bitmap {
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            rule.waitForIdle()
            val shot = instrumentation.uiAutomation.takeScreenshot()
            if (shot != null && inked(shot, paint).pixels >= MIN_INK) {
                keep(shot, step)
                return shot
            }
            if (SystemClock.uptimeMillis() > until) {
                shot?.let { keep(it, "$step-timeout") }
                fail("$step: no ${paint.name.lowercase()} subtitle on the screen in ${timeoutMs / 1000} s")
            }
            SystemClock.sleep(500)
        }
    }

    /**
     * The subtitle in [paint] is whole and inside the picture's area (the `SurfaceView` mpv
     * draws into): its ink touches none of the area's edges, and when [reference] (the ink of the
     * same subtitle in Fit) is given, about as much of it shows, so no line went off screen.
     * Returns how much ink it has.
     */
    fun assertSubtitleInside(shot: Bitmap, paint: SubtitleInk, step: String, reference: Int? = null): Int {
        val area = pictureArea()
        assertTrue(
            "$step: the picture's area $area is not inside the screenshot ${shot.width}×${shot.height}",
            area.left >= 0 && area.top >= 0 && area.right <= shot.width && area.bottom <= shot.height,
        )
        val ink = inked(shot, paint)
        assertTrue("$step: no ${paint.name.lowercase()} subtitle on the screen (${ink.pixels} pixels)", ink.pixels >= MIN_INK)
        val box = ink.box!!
        assertTrue(
            "$step: the subtitle $box reaches the edge of the picture's area $area: it is cut",
            box.left > area.left + EDGE && box.top > area.top + EDGE &&
                box.right < area.right - EDGE && box.bottom < area.bottom - EDGE,
        )
        if (reference != null) {
            assertTrue(
                "$step: ${ink.pixels} pixels of subtitle against $reference in Fit: part of it is missing",
                ink.pixels >= reference / 2 && ink.pixels <= reference * 2,
            )
        }
        return ink.pixels
    }

    /** How many pixels of [paint] the screenshot has, and the box around them. */
    fun inked(shot: Bitmap, paint: SubtitleInk): Inked {
        val pixels = IntArray(shot.width * shot.height)
        shot.copy(Bitmap.Config.ARGB_8888, false).getPixels(pixels, 0, shot.width, 0, 0, shot.width, shot.height)
        var count = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (i in pixels.indices) {
            val p = pixels[i]
            if (!paint.matches(Color.red(p), Color.green(p), Color.blue(p))) continue
            count++
            val x = i % shot.width
            val y = i / shot.width
            if (x < left) left = x
            if (y < top) top = y
            if (x > right) right = x
            if (y > bottom) bottom = y
        }
        return Inked(count, if (count == 0) null else Rect(left, top, right + 1, bottom + 1))
    }

    /**
     * Thin black lines across the picture's plain ground, between the top bar and the subtitles:
     * pixels near black with lighter ground 3 px away on both sides. A clean picture has none.
     */
    fun gridLines(shot: Bitmap): Int {
        val area = pictureArea()
        val picture = shot.copy(Bitmap.Config.ARGB_8888, false)
        fun luma(x: Int, y: Int) = picture.getPixel(x, y).let { (Color.red(it) * 3 + Color.green(it) * 6 + Color.blue(it)) / 10 }
        var lines = 0
        for (y in 230 until 440 step 2) {
            for (x in (area.left + 40) until (area.right - 40) step 2) {
                val c = luma(x, y)
                if (c > 20) continue
                val across = luma(x - 3, y) - c > 25 && luma(x + 3, y) - c > 25
                val down = luma(x, y - 3) - c > 25 && luma(x, y + 3) - c > 25
                if (across || down) lines++
            }
        }
        return lines
    }

    /** The player's controls shown: a tap on the picture shows them, another hides them. */
    fun showControls() = toggleControlsUntil(shown = true)

    /** The controls hidden, so the screenshot is of the picture and its subtitles only. */
    fun hideControls() = toggleControlsUntil(shown = false)

    /** Lets mpv draw what was just asked of it before a screenshot. */
    fun settle() {
        rule.waitForIdle()
        SystemClock.sleep(1_500)
    }

    /** Whether the player's controls show: their back arrow is there. */
    fun controlsShown() = rule.onAllNodes(hasTestTag("player-back")).fetchSemanticsNodes().isNotEmpty()

    /** Whether a node tagged [tag] is on the screen. */
    fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** The play button in the middle of the controls: the picture stays still for the screenshots. */
    fun pause() {
        showControls()
        rule.onNodeWithTag("play-pause").performClick()
        runCatching { rule.waitUntil(5_000) { rule.onAllNodes(hasContentDescription("Play")).fetchSemanticsNodes().isNotEmpty() } }
        rule.waitForIdle()
    }

    /** Where the film is, as the controls say it (`0:00:12`), in seconds. */
    fun elapsed(): Int {
        val text = rule.onNodeWithTag("elapsed").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("")
        return text.split(":").fold(0) { total, part -> total * 60 + part.trim().toInt() }
    }

    /** Waits for [condition], then fails saying [what] if it never came, with a screenshot. */
    fun waitFor(what: String, timeoutMs: Long, condition: () -> Boolean) {
        // What was seen is kept: a condition that lasts a few seconds (Skip intro) may be gone
        // when asked again on a slow emulator.
        val seen = runCatching { rule.waitUntil(timeoutMs) { condition() } }.isSuccess
        if (!seen) screenshot("timeout")
        assertTrue(what, seen)
    }

    /** The settings sheet open: the picture's fit, the speed, the statistics. */
    fun openSettings() {
        showControls()
        if (!tagged("settings-sheet")) rule.onNodeWithTag("settings").performClick()
        waitFor("the settings did not open", 5_000) { tagged("settings-sheet") }
    }

    /** The audio and subtitles panel open. */
    fun openTracks() {
        showControls()
        if (!tagged("tracks-panel")) rule.onNodeWithTag("tracks").performClick()
        waitFor("the audio and subtitles panel did not open", 5_000) { tagged("tracks-panel") }
    }

    /** Whatever panel or sheet is open closes, as Back closes it. */
    fun closePanels() {
        if (!tagged("tracks-panel") && !tagged("settings-sheet")) return
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor("the panel did not close", 5_000) { !tagged("tracks-panel") && !tagged("settings-sheet") }
    }

    private fun toggleControlsUntil(shown: Boolean) {
        closePanels()
        if (controlsShown() == shown) return
        // Off the centre, where the play button is, and off the bars.
        rule.onRoot().performTouchInput { click(Offset(width * 0.3f, height * 0.5f)) }
        runCatching { rule.waitUntil(5_000) { controlsShown() == shown } }
        assertTrue("the controls did not ${if (shown) "show" else "hide"}", controlsShown() == shown)
        rule.waitForIdle()
    }

    private fun keep(shot: Bitmap, step: String) {
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "screens")
        dir.mkdirs()
        File(dir, "${test.methodName}-$step.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Where the `SurfaceView` mpv draws into is on the screen. */
    private fun pictureArea(): Rect {
        var area: Rect? = null
        rule.runOnUiThread {
            val surface = findSurface(rule.activity.window.decorView) ?: return@runOnUiThread
            val at = IntArray(2)
            surface.getLocationOnScreen(at)
            area = Rect(at[0], at[1], at[0] + surface.width, at[1] + surface.height)
        }
        return area ?: error("no SurfaceView on the screen: is the player open?")
    }

    private fun findSurface(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findSurface(view.getChildAt(it)) }
        else -> null
    }

    companion object {
        /** Fewer pixels than this is no subtitle: anti-aliasing, a stray pixel. */
        const val MIN_INK = 200

        /** How close to an edge a subtitle's ink may come before it counts as cut. */
        const val EDGE = 1
    }
}

/**
 * A subtitle colour the generated films never use in their picture, so a subtitle is found on a
 * screenshot by its colour: the SRT is yellow, the ASS magenta.
 */
enum class SubtitleInk(val matches: (Int, Int, Int) -> Boolean) {
    Yellow({ r, g, b -> r > 200 && g > 200 && b < 90 }),
    Magenta({ r, g, b -> r > 200 && g < 90 && b > 200 }),
}

/** The pixels of one [SubtitleInk] on a screenshot, and the box around them. */
data class Inked(val pixels: Int, val box: Rect?)
