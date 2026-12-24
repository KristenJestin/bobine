package org.bobine.app

import android.os.SystemClock
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Date
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The last crash (#334) in the real app: a kept file shows its line in the Settings, its sheet
 * deletes it; none without one; signing out removes it. A screenshot of each.
 */
class LastCrashOnTheEmulatorTest : EmulatorTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** A crash kept as the app would keep it, invented. */
    private fun keepACrash() {
        val about = About("0.5.0 (1234)", "Invented Phone 7", "14 (API 34)")
        val trace = Crashes.trace(IllegalStateException("the player gave up", RuntimeException("the decoder stalled")))
        Crashes.keep(context, Crashes.report(Date(CRASHED_AT), about, "An uncaught exception in main", trace))
    }

    private fun signIn(server: FakeServer) {
        waitFor("no sign-in", 30_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
        waitFor("the Home never showed", 30_000) { tagged("home") }
    }

    /** The Settings from the Home's menu, scrolled to its About. */
    private fun openTheSettings() {
        waitFor("the Home never showed", 30_000) { tagged("menu") }
        rule.onNodeWithTag("menu").performClick()
        waitFor("the Home's menu has no Settings", 5_000) { tagged("settings-menu") }
        rule.onNodeWithTag("settings-menu").performClick()
        waitFor("the Settings did not open", 10_000) { tagged("settings-page") }
        rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("licences"))
        SystemClock.sleep(800)
    }

    @Test
    fun a_kept_crash_shows_its_line_and_its_sheet_deletes_it() {
        keepACrash()
        val date = Crashes.date(context)
        assertTrue("the kept crash says no date", !date.isNullOrBlank())
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openTheSettings()
            waitFor("the Settings have no Last crash", 5_000) { tagged("last-crash") }
            rule.onNodeWithTag("settings-page").performScrollToNode(hasTestTag("last-crash"))
            assertTrue("the line does not say its date", shown(date!!))
            SystemClock.sleep(800)
            screenshot("line")

            rule.onNodeWithTag("last-crash").performClick()
            waitFor("the line opens no sheet", 5_000) { tagged("last-crash-sheet") && tagged("last-crash-share") && tagged("last-crash-delete") }
            SystemClock.sleep(800)
            screenshot("sheet")

            rule.onNodeWithTag("last-crash-delete").performClick()
            waitFor("the line stays once deleted", 5_000) { !tagged("last-crash-sheet") && !tagged("last-crash") }
            assertFalse("the file stays once deleted", Crashes.file(context).exists())
            SystemClock.sleep(800)
            screenshot("deleted")
        }
    }

    @Test
    fun with_no_crash_no_line_and_signing_out_removes_the_file() {
        Crashes.forget(context)
        FakeServer(ROUTES, token = TOKEN).use { server ->
            signIn(server)
            openTheSettings()
            assertFalse("a Last crash with no crash", tagged("last-crash"))
            screenshot("no-crash")
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            waitFor("the Home did not come back", 10_000) { tagged("menu") }

            keepACrash()
            rule.onNodeWithTag("menu").performClick()
            rule.onNodeWithTag("sign-out").performClick()
            waitFor("the sign-out never ended", 30_000) { tagged("address") }
            assertFalse("the file stays after the sign-out", Crashes.file(context).exists())
        }
    }

    private companion object {
        /** 2026-12-24 10:42 UTC. */
        const val CRASHED_AT = 1_798_108_920_000L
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
