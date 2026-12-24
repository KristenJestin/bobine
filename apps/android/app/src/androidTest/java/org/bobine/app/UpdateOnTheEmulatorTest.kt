package org.bobine.app

import android.app.UiAutomation
import android.content.res.Configuration
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The update's card at each of its states, over a fake GitHub (invented versions), and what the
 * phone's own package manager reads of an APK: its package, its version code and its signers.
 */
class UpdateOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /** Waits for [tag] (showing [text]); the screen is kept when it never comes, to see why. */
    private fun waitFor(tag: String, text: String? = null) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
        try {
            rule.waitUntil(30_000) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            runCatching { screenshot("$tag-timeout") }
            throw timeout
        }
    }

    private fun gone(tag: String) {
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }
    }

    private fun show(model: UpdateModel) {
        rule.runOnUiThread {
            rule.activity.setContent {
                BobineTheme {
                    Box(Modifier.fillMaxSize().background(Ink).statusBarsPadding().padding(16.dp)) { UpdateCard(model) }
                }
            }
        }
    }

    /** Android 12 and later: the session asks for no window (#328). */
    @Volatile private var quiet = false

    private fun model(web: Web, packages: Packages, folder: File) = UpdateModel(
        AppVersion.parse(BETA_43)!!,
        GitHub(web, "Bobine/$BETA_43"),
        packages,
        object : Installer {
            override val quiet get() = this@UpdateOnTheEmulatorTest.quiet

            override fun install(apk: File) = SESSION

            override fun abandon(id: Int) {}

            override fun abandonAll() {}
        },
        UpdateMemory(context.getSharedPreferences("update-test", 0).also { it.edit().clear().commit() }),
        folder,
        CoroutineScope(SupervisorJob() + Dispatchers.Main),
    )

    @Test
    fun the_card_shows_each_state_of_an_update() {
        val web = FakeGitHub()
        val packages = FakePackages()
        val folder = File(context.cacheDir, "update-test").apply { deleteRecursively() }
        val model = model(web, packages, folder)
        show(model)

        rule.runOnUiThread { model.start() }
        waitFor("update-title", "New version")
        waitFor("update-line", "0.3.0 beta 44")
        waitFor("update-action", "Update")
        screenshot("offered")

        packages.allowed = false
        rule.onNodeWithTag("update-action").performClick()
        waitFor("update-line", "Android asks once to allow it")
        waitFor("update-action", "Allow")
        screenshot("permission")

        // Allowed on Android's page; back in the app, the download starts, and stops half way.
        packages.allowed = true
        val half = Halting(APK)
        web.apk = { half }
        rule.runOnUiThread { model.resumed() }
        waitFor("update-line", "50%")
        waitFor("update-mark")
        assertTrue("the cross shows while it downloads", rule.onAllNodes(hasTestTag("update-dismiss")).fetchSemanticsNodes().isEmpty())
        screenshot("downloading")

        half.cut()
        waitFor("update-title", "Download cut")
        waitFor("update-line", DOWNLOAD_CUT)
        waitFor("update-action", "Try again")
        screenshot("cut")
        assertTrue("half a file is kept", folder.listFiles().isNullOrEmpty())

        // Whole this time, but not signed by Bobine's key.
        web.apk = { ByteArrayInputStream(APK) }
        packages.archived = Identity(BOBINE, CODE_44, setOf("9c1d"))
        rule.onNodeWithTag("update-action").performClick()
        waitFor("update-title", "Not installed")
        waitFor("update-line", NOT_BOBINE)
        screenshot("refused")
        assertTrue("the refused file is kept", folder.listFiles().isNullOrEmpty())

        rule.onNodeWithTag("update-dismiss").performClick()
        gone("update")
        screenshot("dismissed")

        // Asked, the version hidden is offered again; Bobine's own, it goes to Android's installer.
        packages.archived = Identity(BOBINE, CODE_44, setOf(OUR_KEY))
        rule.runOnUiThread { model.check() }
        waitFor("update-action", "Update")
        rule.onNodeWithTag("update-action").performClick()
        waitFor("update-title", "Installing")
        screenshot("installing")

        // The installer's page, blocked in the background: Continue opens it again.
        val opened = java.util.concurrent.atomic.AtomicInteger()
        rule.runOnUiThread { model.asks(SESSION) { opened.incrementAndGet() } }
        waitFor("update-action", "Continue")
        screenshot("continue")
        rule.onNodeWithTag("update-action").performClick()
        rule.waitUntil(5_000) { opened.get() == 2 }

        // #328: a film open when the download ends, the update waits for it; Android asks nothing.
        rule.runOnUiThread { model.outcome(SESSION, InstallOutcome.Cancelled) }
        quiet = true
        rule.runOnUiThread { model.watching(true) }
        waitFor("update-action", "Update")
        rule.onNodeWithTag("update-action").performClick()
        waitFor("update-title", "Ready to install")
        waitFor("update-line", WAITS_FOR_THE_FILM)
        screenshot("waiting")
        rule.runOnUiThread { model.watching(false) }
        waitFor("update-line", CLOSES_TO_UPDATE)
        screenshot("closes")

        web.listing = "[]"
        rule.runOnUiThread { model.outcome(SESSION, InstallOutcome.Cancelled) }
        rule.runOnUiThread { model.check() }
        waitFor("update-title", "Bobine is up to date")
        screenshot("up-to-date")

        web.listing = null
        rule.runOnUiThread { model.check() }
        waitFor("update-line", GITHUB_UNREACHABLE)
        screenshot("check-failed")
        assertEquals("every request said Bobine and its version only", setOf("Bobine/$BETA_43"), web.agents)
    }

    @After
    fun noUpdate() {
        Updates.given(null)
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    private fun bounds(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow

    private fun px(dp: Float) = with(rule.density) { dp.dp.toPx() }

    /** The Home of the fake server, signed in, its featured title on top; the strip's [model] given first. */
    private fun home(server: FakeServer, model: UpdateModel) {
        val preferences = context.getSharedPreferences(SharedHomeLayouts.NAME, android.content.Context.MODE_PRIVATE)
        SharedHomeLayouts(preferences).keep(BottomBarOnTheEmulatorTest.ACCOUNT, HomeLayout(listOf(Slots.FEATURED), hidden = emptySet()))
        Updates.given(model)
        rule.waitUntil(20_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(BrowseOnTheEmulatorTest.USER)
        rule.onNodeWithTag("password").performTextInput(BrowseOnTheEmulatorTest.PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        waitFor("featured-play")
    }

    private fun turn(rotation: Int, portrait: Boolean) {
        InstrumentationRegistry.getInstrumentation().uiAutomation.setRotation(rotation)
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

    /** The strip there, still, a moment after it came. */
    private fun strip(): Boolean {
        runCatching { rule.waitUntil(10_000) { tagged("update-strip") } }
        SystemClock.sleep(600)
        return tagged("update-strip")
    }

    private fun noStrip(): Boolean {
        runCatching { gone("update-strip") }
        return !tagged("update-strip")
    }

    @Test
    fun the_strip_floats_above_the_bar_on_the_home_only() {
        val web = FakeGitHub()
        val packages = FakePackages()
        val folder = File(context.cacheDir, "update-test").apply { deleteRecursively() }
        val model = model(web, packages, folder)
        val routes = BrowseOnTheEmulatorTest.ROUTES + BottomBarOnTheEmulatorTest.TOP + BottomBarOnTheEmulatorTest.LISTS
        FakeServer(routes, token = BrowseOnTheEmulatorTest.TOKEN).use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            home(server, model)
            SystemClock.sleep(1_000)
            val play = bounds("featured-play")

            // 1. Offered: the strip above the bar, 10 dp from it and from the sides; no row moves.
            rule.runOnUiThread { model.start() }
            assertTrue("the strip never came on the Home", strip())
            screenshot("home-offered")
            val strip = bounds("update-strip")
            val bar = bounds("places")
            val root = rule.onRoot().fetchSemanticsNode().boundsInWindow
            assertEquals("not 10 dp above the bar: $strip, $bar", px(10f), bar.top - strip.bottom, 2f)
            assertEquals("not 10 dp from the left: $strip", px(10f), strip.left - root.left, 2f)
            assertEquals("not 10 dp from the right: $strip", px(10f), root.right - strip.right, 2f)
            assertEquals("a row of the Home moved", play, bounds("featured-play"))
            assertEquals("New version", text("update-title"))
            assertEquals("0.3.0 beta 44", text("update-line"))

            // 10. A screen reader hears the title once as it changes, the line, the button; the mark is silent.
            val title = rule.onNodeWithTag("update-title", useUnmergedTree = true).fetchSemanticsNode().config
            assertEquals(LiveRegionMode.Polite, title.getOrNull(SemanticsProperties.LiveRegion))
            val line = rule.onNodeWithTag("update-line", useUnmergedTree = true).fetchSemanticsNode().config
            assertEquals("the percent is said at each change", null, line.getOrNull(SemanticsProperties.LiveRegion))
            val mark = rule.onNodeWithTag("update-mark", useUnmergedTree = true).fetchSemanticsNode().config
            assertTrue("the mark says something", mark.getOrNull(SemanticsProperties.ContentDescription) == null && mark.getOrNull(SemanticsProperties.Text) == null)

            // 2. The Home scrolled to its end: its last row is read whole above the strip.
            repeat(12) {
                val range = rule.onNodeWithTag("home").fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                if (range.value() < range.maxValue()) rule.onNodeWithTag("home").performTouchInput { swipeUp() }
                idle()
            }
            SystemClock.sleep(800)
            screenshot("home-end")
            val lowest = rule.onNodeWithTag("home").onChildren().fetchSemanticsNodes().maxOf { it.boundsInWindow.bottom }
            assertTrue("the last row is under the strip: $lowest, ${bounds("update-strip")}", lowest <= bounds("update-strip").top + 0.5f)
            rule.onNodeWithTag("place-home").performClick()
            waitFor("featured-play")

            // 3. Not on Favorites, Search, a title's page, nor over the player; back on the Home, it is there.
            rule.onNodeWithTag("place-lists").performClick()
            assertTrue("the strip floats over the Favorites", noStrip())
            screenshot("favorites")
            rule.onNodeWithTag("place-search").performClick()
            assertTrue("the strip floats over the Search", noStrip())
            rule.runOnUiThread {
                val window = rule.activity.window
                WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
            }
            waitFor("place-home")
            rule.onNodeWithTag("place-home").performClick()
            assertTrue("the strip did not come back on the Home", strip())
            rule.onNodeWithTag("featured-more").performClick()
            assertTrue("the strip floats over a title's page", noStrip())
            screenshot("title")
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            assertTrue("the strip did not come back from the title's page", strip())
            rule.runOnUiThread { model.watching(true) }
            assertTrue("the strip floats with a film open", noStrip())
            rule.runOnUiThread { model.watching(false) }
            assertTrue("the strip did not come back once the film closed", strip())

            // 4. Downloading: the arc and the words follow the progress; nothing to hide meanwhile.
            val half = Halting(APK)
            web.apk = { half }
            rule.onNodeWithTag("update-action").performClick()
            waitFor("update-line", "50%")
            assertEquals("Downloading", text("update-title"))
            assertTrue("the cross shows while it downloads", !tagged("update-dismiss") && !tagged("update-action"))
            screenshot("home-downloading")

            // 7. Cut: Try again starts it over, and the strip never leaves.
            half.cut()
            waitFor("update-title", "Download cut")
            screenshot("home-cut")
            quiet = true
            web.apk = { ByteArrayInputStream(APK) }
            rule.onNodeWithTag("update-action").performClick()

            // 6. Installing: the holes would turn, but not with the animations off.
            waitFor("update-title", "Installing")
            assertTrue("the strip left as the download started over", tagged("update-strip"))
            assertEquals(CLOSES_TO_UPDATE, text("update-line"))
            screenshot("home-installing")

            // Landscape: no wider than 420 dp, in the middle.
            turn(UiAutomation.ROTATION_FREEZE_90, portrait = false)
            assertTrue("the strip is gone in landscape", strip())
            screenshot("home-landscape")
            val wide = bounds("update-strip")
            val window = rule.onRoot().fetchSemanticsNode().boundsInWindow
            assertTrue("the strip stretches: $wide", wide.width <= px(420f) + 1f)
            assertEquals("the strip is not in the middle: $wide in $window", (window.left + window.right) / 2, (wide.left + wide.right) / 2, px(30f))
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)

            // 8. The cross hides the strip.
            rule.runOnUiThread { model.outcome(SESSION, InstallOutcome.Cancelled) }
            waitFor("update-dismiss")
            rule.onNodeWithTag("update-dismiss").performClick()
            assertTrue("the cross does not hide the strip", noStrip())
            assertEquals(UpdateState.Hidden, model.state)
        }
    }

    @Test
    fun the_strip_fits_a_narrow_phone_with_the_largest_font() {
        val model = model(FakeGitHub(), FakePackages(), File(context.cacheDir, "update-test").apply { deleteRecursively() })
        val routes = BrowseOnTheEmulatorTest.ROUTES + BottomBarOnTheEmulatorTest.TOP + BottomBarOnTheEmulatorTest.LISTS
        FakeServer(routes, token = BrowseOnTheEmulatorTest.TOKEN).use { server ->
            turn(UiAutomation.ROTATION_FREEZE_0, portrait = true)
            home(server, model)
            rule.runOnUiThread {
                rule.activity.setContent {
                    val density = LocalDensity.current
                    BobineTheme {
                        Box(Modifier.fillMaxSize().background(Ink)) {
                            Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                CompositionLocalProvider(LocalDensity provides Density(density.density, BottomBarOnTheEmulatorTest.LARGEST_FONT)) {
                                    App(rule.activity.core, Phone.downloads(rule.activity))
                                }
                            }
                        }
                    }
                }
            }
            waitFor("featured-play")
            rule.runOnUiThread { model.start() }
            assertTrue("the strip never came on the narrow Home", strip())
            screenshot("narrow-largest-font")
            val width = px(NARROW.toFloat())
            val strip = bounds("update-strip")
            listOf("update-mark", "update-title", "update-line", "update-action", "update-dismiss").forEach { tag ->
                val node = bounds(tag)
                assertTrue("$tag is cut: $node in $strip", node.left >= strip.left - 0.5f && node.right <= strip.right + 0.5f && node.right <= width + 0.5f && node.width > 1f)
            }
            assertTrue("the strip leaves the screen: $strip", strip.left >= 0f && strip.right <= width + 0.5f)
            val words = bounds("update-line")
            val button = bounds("update-action")
            assertTrue("the button squeezes the text rather than going under it: $words, $button", button.top >= words.bottom - 0.5f)
            assertTrue("the title runs under the cross", bounds("update-title").right <= bounds("update-dismiss").left + 0.5f)
            assertTrue("the strip covers the bar", strip.bottom <= bounds("places").top)
        }
    }

    /** The text [tag] shows. */
    private fun text(tag: String): String =
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }

    @Test
    fun android_reads_the_package_version_and_signers_of_an_apk() {
        assertNull("a debug build on an emulator looks for its next version", lookingVersion(context))
        val packages = AndroidPackages(context)
        val installed = packages.installed()
        assertNotNull("the installed app's signature cannot be read", installed)
        installed!!
        assertEquals(BOBINE, installed.packageName)
        assertTrue("signers: ${installed.signers}", installed.signers.isNotEmpty() && installed.signers.all { Regex("[0-9a-f]{64}").matches(it) })

        val own = packages.archive(File(context.packageCodePath))
        assertEquals("the app's own APK, read as a file", installed, own)
        assertEquals("the same version code is not newer", NOT_NEWER, vet(own, installed))

        // The test APK: another package.
        val tests = packages.archive(File(instrumentation.context.packageCodePath))
        assertEquals("$BOBINE.test", tests?.packageName)
        assertEquals(NOT_BOBINE, vet(tests, installed))

        val junk = File(context.cacheDir, "junk.apk").apply { writeText("not an APK") }
        assertNull("a file that is no APK is read", packages.archive(junk))
        assertEquals(NOT_BOBINE, vet(packages.archive(junk), installed))
    }

    private class FakeGitHub : Web {
        @Volatile
        var listing: String? = """[{"tag_name":"v0.3.0-beta.44","draft":false,"prerelease":true,"assets":[""" +
            """{"name":"bobine-0.3.0-beta.44.apk","size":${APK.size},"browser_download_url":"$DOWNLOAD_URL"}]}]"""

        @Volatile
        var apk: () -> InputStream = { ByteArrayInputStream(APK) }
        val agents: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

        override fun get(url: URL, userAgent: String, accept: String): Reply {
            agents += userAgent
            return when (url.toString()) {
                GitHub.RELEASES -> listing?.let { Reply(200, null, ByteArrayInputStream(it.toByteArray())) }
                    ?: Reply(500, null, ByteArrayInputStream(ByteArray(0)))
                DOWNLOAD_URL -> Reply(302, ASSET_URL, ByteArrayInputStream(ByteArray(0)))
                ASSET_URL -> Reply(200, null, apk())
                else -> Reply(404, null, ByteArrayInputStream(ByteArray(0)))
            }
        }
    }

    private class FakePackages : Packages {
        @Volatile
        var archived: Identity? = Identity(BOBINE, CODE_44, setOf(OUR_KEY))

        @Volatile
        var allowed = true

        override fun installed() = Identity(BOBINE, CODE_43, setOf(OUR_KEY))

        override fun archive(apk: File) = archived

        override fun canInstall() = allowed
    }

    /** [bytes], which stop half way until [cut]: the network goes then. */
    private class Halting(private val bytes: ByteArray) : InputStream() {
        private val going = CountDownLatch(1)
        private var at = 0

        fun cut() = going.countDown()

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val half = bytes.size / 2
            if (at == half) {
                going.await(60, TimeUnit.SECONDS)
                throw IOException("connection reset")
            }
            val n = minOf(len, half - at)
            System.arraycopy(bytes, at, b, off, n)
            at += n
            return n
        }
    }

    companion object {
        /** A narrow phone, in dp. */
        const val NARROW = 320
        const val BETA_43 = "0.3.0-beta.43"
        const val SESSION = 7
        const val CODE_43 = 3003043L
        const val CODE_44 = 3003044L
        const val OUR_KEY = "0f3a"
        const val DOWNLOAD_URL = "https://github.com/KristenJestin/bobine/releases/download/v0.3.0-beta.44/bobine-0.3.0-beta.44.apk"
        const val ASSET_URL = "https://release-assets.githubusercontent.com/apk/44"
        val APK = ByteArray(400_000) { (it % 251).toByte() }
    }
}
