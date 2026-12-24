package org.bobine.app

import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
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

    /** Whether the line [tag] says [choice]. */
    private fun says(tag: String, choice: String) = rule.onAllNodes(hasTestTag(tag) and hasText(choice, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun the_page_fits_a_narrow_phone_with_the_largest_font() {
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            rule.runOnUiThread {
                rule.activity.setContent {
                    val density = LocalDensity.current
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
            openTheSettings("narrow")
            val width = with(rule.density) { NARROW.dp.toPx() }
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("remove-watched"))
            SystemClock.sleep(800)
            screenshot("narrow-downloads")
            listOf("quality-wifi", "quality-mobile-data", "skip-intros", "play-next", "wifi-only", "remove-watched", "licences").forEach { tag ->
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
