package org.bobine.app

import android.app.PictureInPictureParams
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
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
    init {
        // The logo of the start (#313) plays in its own tests only: the rule's activity is a start
        // from the icon, and every other test would lose more than a second to it.
        StartLogo.animations = { false }
    }

    /**
     * The `v2` rule runs the app's effects on a `StandardTestDispatcher` (#265): what comes back
     * from another thread is queued, and the test clock runs it on the main thread, as the app
     * does. The first rule ran it on the thread it came back on, and recomposed there.
     */
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val test = TestName()

    /**
     * Each test starts with the player's defaults: the app keeps the fit mode a test leaves. Whatever
     * network the emulator is on, a film of the server starts as its file: a test of the quality
     * says which it wants.
     */
    @Before
    fun forgetThePlayerSettings() {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        SharedPlayerPrefs(preferences).mobileQuality = null
        // The Favorites open on All, the last added first (#285).
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(SharedListsChoice.NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Each test starts with the Home's own order (#284): a test's order stays out of the next. */
    @Before
    fun forgetTheHomeOrder() {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(SharedHomeLayouts.NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    /**
     * Each library opens by title, with no filter (#397): its sort is kept on the phone, from one
     * test to the next, before the app gives [LibraryAsks] its preferences.
     */
    @Before
    fun forgetTheLibraries() {
        LibraryAsks.forget()
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(LibraryAsks.NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** A crash of a test before stays out of this one's Settings (#334). */
    @Before
    fun forgetTheLastCrash() {
        Crashes.forget(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    /**
     * The permission to notify is there: the first start signed in would ask it (#243), and its
     * dialog would cover the pages the tests drive.
     */
    @Before
    fun allowNotifications() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(instrumentation.targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * The app is closed with no small window to slip into. The rule closes it by opening an empty
     * activity of its own over it: a film still playing could go into the small window as its
     * activity finished, and leave the next test a system that still had a small window in hand
     * (#349; seen in the logs of a failed run, not proven to be its cause).
     */
    @After
    fun noSmallWindowAsTheRuleCloses() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val off = PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()
        rule.runOnUiThread { runCatching { rule.activity.setPictureInPictureParams(off) } }
    }

    /**
     * The next test starts signed out, as a phone just installed: the token is forgotten. The
     * session is read from the vault first: an activity made again during the test (a change of
     * the navigation bar's overlay) has a core of its own, whose session the app's start may not
     * have read yet, and a core with no session forgets nothing (#265).
     */
    @After
    fun signOut() {
        val core = rule.activity.core
        thread {
            runCatching {
                core.restore()
                core.signOut()
            }
        }.join()
    }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** How many films this test opened. */
    private var openings = 0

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
        // A new App each time: setContent keeps the composition, and with it the film closed before.
        val opening = ++openings
        rule.runOnUiThread { rule.activity.setContent { key(opening) { BobineTheme { App(rule.activity.core, start = Uri.fromFile(file)) } } } }
        idle()
    }

    /** The app did what it could: what was queued runs with the clock's next frame, then it is idle. */
    fun idle() {
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
    }

    /** The screen now, kept as `screens/<test>-<step>.png`. */
    fun screenshot(step: String): Bitmap {
        idle()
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
            idle()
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
            idle()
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
    fun inked(shot: Bitmap, paint: SubtitleInk): Inked = inked(shot, paint.matches)

    /** How many pixels the screenshot has that [matches] takes, and the box around them. */
    fun inked(shot: Bitmap, matches: (Int, Int, Int) -> Boolean): Inked {
        val pixels = IntArray(shot.width * shot.height)
        shot.copy(Bitmap.Config.ARGB_8888, false).getPixels(pixels, 0, shot.width, 0, 0, shot.width, shot.height)
        var count = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (i in pixels.indices) {
            val p = pixels[i]
            if (!matches(Color.red(p), Color.green(p), Color.blue(p))) continue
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
     * How many lines of a black grid the picture on [shot] is drawn under (#226): columns (rows) of
     * the player's area where, in at least [GRID_SHARE] of its rows (columns), a pixel near black
     * has lighter ground within [GRID_REACH] px on both sides, so lines 1 to 5 px thick. A clean
     * picture, the subtitles, the controls and the panels give none; 0 without a player.
     */
    fun gridLines(shot: Bitmap): Int {
        val area = findPictureArea() ?: return 0
        val w = shot.width
        val pixels = IntArray(w * shot.height)
        shot.copy(Bitmap.Config.ARGB_8888, false).getPixels(pixels, 0, w, 0, 0, w, shot.height)
        val luma = IntArray(pixels.size)
        for (i in pixels.indices) luma[i] = (Color.red(pixels[i]) * 3 + Color.green(pixels[i]) * 6 + Color.blue(pixels[i])) / 10
        // Near black, and lighter ground within reach on both sides, [stride] apart (1 across, w down).
        fun onLine(i: Int, stride: Int): Boolean {
            val c = luma[i]
            if (c > 20) return false
            var before = false
            var after = false
            for (d in 1..GRID_REACH) {
                if (luma[i - d * stride] - c > 25) before = true
                if (luma[i + d * stride] - c > 25) after = true
            }
            return before && after
        }
        val left = maxOf(area.left, 0) + GRID_INSET
        val top = maxOf(area.top, 0) + GRID_INSET
        val right = minOf(area.right, w) - GRID_INSET
        val bottom = minOf(area.bottom, shot.height) - GRID_INSET
        if (right <= left || bottom <= top) return 0
        var lines = 0
        for (x in left until right) {
            var hits = 0
            for (y in top until bottom step 2) if (onLine(y * w + x, 1)) hits++
            if (hits >= (bottom - top) / 2 * GRID_SHARE) lines++
        }
        for (y in top until bottom) {
            var hits = 0
            for (x in left until right step 2) if (onLine(y * w + x, w)) hits++
            if (hits >= (right - left) / 2 * GRID_SHARE) lines++
        }
        return lines
    }

    /** The player's controls shown: a tap on the picture shows them, another hides them. */
    fun showControls() = toggleControlsUntil(shown = true)

    /** The controls hidden, so the screenshot is of the picture and its subtitles only. */
    fun hideControls() = toggleControlsUntil(shown = false)

    /** Lets mpv draw what was just asked of it before a screenshot. */
    fun settle() {
        idle()
        SystemClock.sleep(1_500)
    }

    /** Whether the player's controls show: their back arrow is there. */
    fun controlsShown() = rule.onAllNodes(hasTestTag("player-back")).fetchSemanticsNodes().isNotEmpty()

    /** Whether a node tagged [tag] is on the screen. */
    fun tagged(tag: String) = rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** The Downloads, from the menu of the Home's first page (#294). */
    fun openDownloads() {
        if (tagged("downloads-title")) return
        rule.onNodeWithTag("place-home").performClick()
        idle()
        // A page over the Home: a second tap goes back to its first page, where the menu is.
        if (!tagged("menu")) {
            rule.onNodeWithTag("place-home").performClick()
            idle()
        }
        rule.waitUntil(20_000) { tagged("menu") }
        rule.onNodeWithTag("menu").performClick()
        rule.waitUntil(10_000) { tagged("menu-downloads") }
        rule.onNodeWithTag("menu-downloads").performClick()
        idle()
    }

    /** The play button in the middle of the controls: the picture stays still for the screenshots. */
    fun pause() {
        showControls()
        rule.onNodeWithTag("play-pause").performClick()
        runCatching { rule.waitUntil(5_000) { rule.onAllNodes(hasContentDescription("Play")).fetchSemanticsNodes().isNotEmpty() } }
        idle()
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
        // A question the screen could not answer that time is asked again, and said if it never could.
        var unanswered: Throwable? = null
        val seen = runCatching {
            rule.waitUntil(timeoutMs) { runCatching(condition).onFailure { unanswered = it }.getOrDefault(false) }
        }.isSuccess
        if (seen) return
        screenshot("timeout")
        throw AssertionError("$what; ${screenSays()}", unanswered)
    }

    /**
     * What the screen holds, said for a failure's message: the rule's activity and its state, the
     * display's rotation, the Compose roots the rule sees, and the test tags each of the
     * activity's Compose views has (#265).
     */
    fun screenSays(): String {
        val says = StringBuilder()
        runCatching {
            rule.runOnUiThread {
                val activity = rule.activity
                val stage = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity)
                val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                says.append("the rule's activity ${activity.javaClass.simpleName}@${System.identityHashCode(activity)} is $stage")
                says.append(", resumed: ${resumed.map { "${it.javaClass.simpleName}@${System.identityHashCode(it)}" }}")
                says.append(", orientation ${activity.resources.configuration.orientation}")
                composeViews(activity.window.decorView).forEachIndexed { i, view ->
                    val tags = mutableListOf<String>()
                    fun walk(node: SemanticsNode) {
                        node.config.getOrNull(SemanticsProperties.TestTag)?.let { tags += it }
                        node.children.forEach(::walk)
                    }
                    walk(view.semanticsOwner.unmergedRootSemanticsNode)
                    val shown = (view as View).let { "${it.width}x${it.height}, attached ${it.isAttachedToWindow}, shown ${it.isShown}" }
                    says.append("; Compose view $i ($shown) tags ${tags.take(20)}")
                }
            }
        }.onFailure { says.append("; the activity could not be read: $it") }
        runCatching { says.append("; the rule sees ${rule.onAllNodes(isRoot()).fetchSemanticsNodes().size} Compose roots") }
            .onFailure { says.append("; the rule sees no Compose root: ${it.message?.lines()?.first()}") }
        return says.toString()
    }

    private fun composeViews(view: View): List<ViewRootForTest> = when (view) {
        is ViewRootForTest -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeViews(view.getChildAt(it)) }
        else -> emptyList()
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
        idle()
    }

    /** Kept, and when the player is on the screen, its picture is not drawn under a grid (#226). */
    private fun keep(shot: Bitmap, step: String) {
        save(shot, step)
        val lines = gridLines(shot)
        // A picture stretched by the system (#253) has lines too: what was seen is said.
        assertTrue("$step: the picture is drawn under a black grid ($lines lines), ${filmGroundSays(shot)}", lines < GRID)
    }

    /** Kept as `screens/<test>-<step>.png`, checked for nothing. */
    fun save(shot: Bitmap, step: String) {
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "screens")
        dir.mkdirs()
        File(dir, "${test.methodName}-$step.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * The box around the generated films' ground (`0x1f3b5c`, `emulator.sh`) on [shot]: where the
     * picture is drawn, whatever covers part of it. Its blue is looked for, not its exact colour:
     * the controls' shade darkens it at the top and the bottom. Null when too little of it shows.
     */
    fun filmGround(shot: Bitmap): Rect? {
        val ground = inked(shot) { r, g, b -> b > r + 12 && b >= g && b > 20 }
        return ground.box.takeIf { ground.pixels >= MIN_GROUND }
    }

    /** Where the film's ground is and its ratio, said for a failure's message. */
    fun filmGroundSays(shot: Bitmap): String = filmGround(shot)?.let {
        "the film's ground at $it, ratio ${String.format(Locale.ROOT, "%.2f", it.width().toDouble() / it.height())}"
    } ?: "no film's ground on the screen"

    /** Where the `SurfaceView` mpv draws into is on the screen. */
    private fun pictureArea(): Rect = findPictureArea() ?: error("no SurfaceView on the screen: is the player open?")

    /** Where the `SurfaceView` mpv draws into is on the screen, if the player is open. */
    private fun findPictureArea(): Rect? {
        var area: Rect? = null
        rule.runOnUiThread {
            val surface = findSurface(rule.activity.window.decorView) ?: return@runOnUiThread
            val at = IntArray(2)
            surface.getLocationOnScreen(at)
            area = Rect(at[0], at[1], at[0] + surface.width, at[1] + surface.height)
        }
        return area
    }

    private fun findSurface(view: View): SurfaceView? = when (view) {
        is SurfaceView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findSurface(view.getChildAt(it)) }
        else -> null
    }

    companion object {
        /** Fewer pixels than this is no subtitle: anti-aliasing, a stray pixel. */
        const val MIN_INK = 200

        /** Fewer pixels of the films' ground than this is no picture. */
        const val MIN_GROUND = 10_000

        /** How close to an edge a subtitle's ink may come before it counts as cut. */
        const val EDGE = 1

        /** As many lines as this are a grid: the captures of #226 had 32 and more, clean ones none. */
        const val GRID = 2

        /** The share of a column's (row's) length a grid's line darkens, at the least. */
        const val GRID_SHARE = 0.3

        /** How far from a dark pixel the lighter ground may be: a line up to 5 px thick. */
        const val GRID_REACH = 6

        /** The margin kept off the player's edges, where the film's own frame is. */
        const val GRID_INSET = 40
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
