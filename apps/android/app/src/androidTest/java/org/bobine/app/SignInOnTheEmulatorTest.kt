package org.bobine.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real app and the real Rust core sign in to a fake Jellyfin server inside the test: the Home
 * shows once the server accepted the token, the token is kept only sealed by the
 * Keystore, the app reopened goes straight past the sign-in, and Sign out forgets the token. The
 * screenshots never show the password: its field shows dots.
 */
class SignInOnTheEmulatorTest : EmulatorTest() {
    private val prefs = File(InstrumentationRegistry.getInstrumentation().targetContext.dataDir, "shared_prefs/${MainActivity.TOKENS}.xml")

    private fun kept() = if (prefs.exists()) prefs.readText() else ""

    private fun waitFor(tag: String, text: String? = null) = rule.waitUntil(20_000) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text)
        rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun signing_in_to_a_server_reaches_the_home_with_the_token_sealed() {
        FakeServer(ROUTES).use { server ->
            waitFor("address")
            screenshot("sign-in")

            // A test before this one may have left its server's address, as a sign-out does.
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            fun named() = rule.onAllNodes(hasText("Invented Lighthouse", substring = true)).fetchSemanticsNodes().isNotEmpty()
            runCatching { rule.waitUntil(10_000) { named() } }
            screenshot("filled")
            assertTrue("the server's name is not shown once its address is left", named())

            // The keyboard's Go, as a thumb would: in landscape the keyboard covers the button.
            rule.onNodeWithTag("password").performImeAction()
            waitFor("home")
            screenshot("signed-in")
            assertTrue("the server was not asked with the token", server.requests.any { it.startsWith("GET /UserItems/Resume") })
            assertTrue("no sealed token is kept", kept().contains("sealed:"))
            assertFalse("the token is kept in clear", kept().contains(TOKEN))
            assertFalse("the password is kept", kept().contains(PASSWORD))

            rule.activityRule.scenario.recreate()
            waitFor("home")
            screenshot("reopened")

            rule.onNodeWithTag("menu").performClick()
            rule.onNodeWithTag("sign-out").performClick()
            waitFor("address")
            screenshot("signed-out")
            assertFalse("the sealed token is still kept", kept().contains("sealed:"))
        }
    }

    @Test
    fun a_refused_core_shows_the_sign_in_with_its_error() {
        FakeServer(ROUTES).use { server ->
            waitFor("address")
            // An account file the core cannot read, as a damaged one: the app reopened on it used to
            // crash at every start.
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            File(context.filesDir, "jellyfin.toml").writeText("device_id = [ not toml\n")
            rule.activityRule.scenario.recreate()
            fun refused() = rule.onAllNodes(hasText(DAMAGED)).fetchSemanticsNodes().isNotEmpty()
            runCatching { rule.waitUntil(20_000) { refused() } }
            screenshot("refused")
            assertTrue("the sign-in does not ask to sign in again", refused())
            assertTrue("the sign-in shows the file's path", rule.onAllNodes(hasText("jellyfin.toml", substring = true)).fetchSemanticsNodes().isEmpty())

            // Signing in starts afresh.
            rule.onNodeWithTag("address").performTextReplacement(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            waitFor("home")
            screenshot("signed-in")

            rule.onNodeWithTag("menu").performClick()
            rule.onNodeWithTag("sign-out").performClick()
            waitFor("address")
        }
    }

    private companion object {
        const val DAMAGED = "Your sign-in on this phone could not be read. Sign in again."
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"

        /** What Jellyfin answers, invented. */
        val ROUTES = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[{"Name":"Films","Id":"11111111111111111111111111111111","CollectionType":"movies","Type":"CollectionFolder"}],"TotalRecordCount":1}""",
            "/Sessions/Logout" to "",
            // The Home's rows, empty: this library has nothing yet.
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[]",
        )
    }
}
