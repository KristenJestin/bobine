package org.bobine.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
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
        waitFor("update-title", "Bobine 0.3.0-beta.44 is out")
        waitFor("update-action", "Update")
        screenshot("offered")

        packages.allowed = false
        rule.onNodeWithTag("update-action").performClick()
        waitFor("update-line", "allow Bobine to install apps")
        waitFor("update-action", "Allow")
        screenshot("permission")

        // Allowed on Android's page; back in the app, the download starts, and stops half way.
        packages.allowed = true
        val half = Halting(APK)
        web.apk = { half }
        rule.runOnUiThread { model.resumed() }
        waitFor("update-line", "50%")
        waitFor("update-progress")
        screenshot("downloading")

        half.cut()
        waitFor("update-line", DOWNLOAD_CUT)
        waitFor("update-action", "Try again")
        screenshot("cut")
        assertTrue("half a file is kept", folder.listFiles().isNullOrEmpty())

        // Whole this time, but not signed by Bobine's key.
        web.apk = { ByteArrayInputStream(APK) }
        packages.archived = Identity(BOBINE, CODE_44, setOf("9c1d"))
        rule.onNodeWithTag("update-action").performClick()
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
        waitFor("update-title", "Installing Bobine 0.3.0-beta.44")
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
