package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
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
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Settings page (#241) in the real app, over the real Rust core and a fake server inside the
 * test: opened from the Home's menu, at its top and at its bottom, the licences it opens, and the
 * same on a narrow phone with the largest font. A screenshot of each.
 */
class SettingsOnTheEmulatorTest : EmulatorTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * A release's update given to the app (#387): an emulator's build never looks, and its Settings
     * would show neither Check for updates nor Get the betas. Its GitHub, invented, has nothing newer.
     */
    private fun givenUpdates() = UpdateModel(
        AppVersion.parse("0.3.0")!!,
        GitHub(Web { _, _, _ -> Reply(200, null, ByteArrayInputStream("[]".toByteArray())) }, "Bobine/0.3.0"),
        object : Packages {
            override fun installed(): Identity? = null

            override fun archive(apk: File): Identity? = null

            override fun canInstall() = false
        },
        object : Installer {
            override fun install(apk: File) = 0

            override fun abandon(id: Int) {}

            override fun abandonAll() {}
        },
        UpdateMemory(context.getSharedPreferences("update-test", 0).also { it.edit().clear().commit() }),
        File(context.cacheDir, "update-test"),
        CoroutineScope(SupervisorJob() + Dispatchers.Main),
    ).also { Updates.given(it) }

    @After
    fun noUpdate() {
        Updates.given(null)
    }

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun signIn(server: FakeServer) {
        waitFor("no sign-in", 30_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        waitFor("the Home never showed", 30_000) { tagged("home") }
    }

    /** The Settings from the Home's menu, scrolled to its top and to its bottom: a screenshot of each. */
    private fun openTheSettings(step: String) {
        waitFor("the Home never showed", 30_000) { tagged("menu") }
        rule.onNodeWithTag("menu").performClick()
        waitFor("the Home's menu has no Settings", 5_000) { tagged("settings-menu") }
        rule.onNodeWithTag("settings-menu").performClick()
        waitFor("the Settings did not open", 10_000) { tagged("settings-page") }
        // The server's version comes once it answered.
        waitFor("the server's version is not said", 10_000) { shown("10.10.7") }
        SystemClock.sleep(800)
        screenshot("$step-top")
        rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("licences"))
        SystemClock.sleep(800)
        screenshot("$step-bottom")
    }

    @Test
    fun the_page_says_the_version_of_the_app() {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        assertTrue("the APK has no version", version.isNotBlank())
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openTheSettings("page")
            assertTrue("the version $version is not on the page", shown(version))
            // The player's qualities, each line saying its choice: Original, as the tests start with.
            assertTrue("no quality on Wi-Fi", says("quality-wifi", "Original"))
            assertTrue("no quality over mobile data", says("quality-mobile-data", "Original"))
            assertTrue("the page does not say whose languages the subtitles follow", shown("Your languages are those of your Jellyfin account."))

            rule.onNodeWithTag("licences").performClick()
            waitFor("the licences did not open", 10_000) { shown("libmpv") }
            SystemClock.sleep(800)
            screenshot("licences")
            // A text (#309): its headings, its links, no Markdown left.
            assertTrue("the licences have no heading", shown("Third-party notices"))
            assertFalse("the licences show their Markdown", shown("# Third-party") || shown("](http") || shown("```"))
        }
    }

    @Test
    fun each_quality_is_one_line_that_says_its_choice() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openTheSettings("qualities")
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("quality-wifi"))
            assertTrue("the line does not say its choice", says("quality-wifi", "Original"))
            assertFalse("the nine qualities take the page", tagged("quality-wifi-0"))

            // Its press opens the app's sheet with the nine; a choice closes it, the line says it.
            rule.onNodeWithTag("quality-wifi").performClick()
            waitFor("the line opens no sheet", 5_000) { tagged("quality-wifi-sheet") && tagged("quality-wifi-4000000") }
            SystemClock.sleep(800)
            screenshot("quality-sheet")
            rule.onNodeWithTag("quality-wifi-4000000").performClick()
            waitFor("the line does not say the quality chosen", 5_000) { !tagged("quality-wifi-sheet") && says("quality-wifi", "4 Mb/s") }
            SystemClock.sleep(800)
            screenshot("quality-chosen")
        }
    }

    @Test
    fun the_betas_switch_is_one_line_with_a_name_and_a_state() {
        givenUpdates()
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openTheSettings("betas")
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("get-betas"))
            val line = rule.onNodeWithTag("get-betas").fetchSemanticsNode().config
            assertEquals("Get the betas is not a switch", Role.Switch, line.getOrNull(SemanticsProperties.Role))
            assertEquals("Get the betas is not off on a release", ToggleableState.Off, line.getOrNull(SemanticsProperties.ToggleableState))
            assertTrue("the line has no name", says("get-betas", "Get the betas"))
            // The state said once: nothing inside the line is a switch of its own.
            val inside = rule.onAllNodes(hasAnyAncestor(hasTestTag("get-betas")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState), useUnmergedTree = true)
            assertTrue("the state is said twice", inside.fetchSemanticsNodes().isEmpty())
            SystemClock.sleep(800)
            screenshot("betas-off")

            // The whole line turns it on, and the card under it says what the look found.
            rule.onNodeWithTag("get-betas").performClick()
            waitFor("Get the betas did not turn on", 5_000) {
                rule.onNodeWithTag("get-betas").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
            }
            waitFor("the card does not say what the look found", 10_000) {
                rule.onAllNodes(hasTestTag("update-title") and hasText("Bobine is up to date")).fetchSemanticsNodes().isNotEmpty()
            }
            SystemClock.sleep(800)
            screenshot("betas-on")
        }
    }

    /** Whether the line [tag] says [choice]. */
    private fun says(tag: String, choice: String) = rule.onAllNodes(hasTestTag(tag) and hasText(choice, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun the_page_fits_a_narrow_phone_with_the_largest_font() {
        givenUpdates()
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            val start = Any()
            rule.runOnUiThread {
                rule.activity.setContent {
                    val density = LocalDensity.current
                    key(start) {
                        BobineTheme {
                            Box(Modifier.fillMaxSize().background(Ink)) {
                                Box(Modifier.width(NARROW.dp).fillMaxHeight()) {
                                    CompositionLocalProvider(LocalDensity provides Density(density.density, LARGEST_FONT)) {
                                        App(rule.activity.core, Phone.downloads(context))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            openTheSettings("narrow")
            val width = with(rule.density) { NARROW.dp.toPx() }
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("remove-watched"))
            SystemClock.sleep(800)
            screenshot("narrow-downloads")
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("get-betas"))
            SystemClock.sleep(800)
            screenshot("narrow-betas")
            listOf("quality-wifi", "quality-mobile-data", "skip-intros", "play-next", "wifi-only", "remove-watched", "get-betas", "check-updates", "licences").forEach { tag ->
                // Each on the screen when it is measured: one scrolled out has no bounds.
                rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag(tag))
                val bounds = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
                assertTrue("$tag is cut: $bounds in $width", bounds.left >= 0f && bounds.right <= width + 0.5f && bounds.width > 1f)
            }
        }
    }

    private companion object {
        const val NARROW = 360

        /** Android's largest font size. */
        const val LARGEST_FONT = 2f
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"

        /** What Jellyfin answers, invented: a server with nothing in it. */
        val ROUTES: Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[],"TotalRecordCount":0}""",
            "/Sessions/Logout" to "",
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[]",
        )
    }
}
