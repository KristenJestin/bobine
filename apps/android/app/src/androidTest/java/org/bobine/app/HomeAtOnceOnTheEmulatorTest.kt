package org.bobine.app

import androidx.compose.ui.test.hasText
import androidx.test.platform.app.InstrumentationRegistry
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource

/**
 * A first start signed in, whose Home the core keeps, before the activity starts: then the server
 * holds its Continue watching, and with it the fresh Home, until the test lets it go.
 */
class HomeKeptBeforeTheStart : ExternalResource() {
    private var server: FakeServer? = null
    private val letGo = CountDownLatch(1)

    @Volatile
    private var holding = false

    /** The held answer went. */
    @Volatile
    var answered = false
        private set

    override fun before() {
        val resume = ROUTES.getValue("/UserItems/Resume")
        val held = {
            if (holding) {
                letGo.await(30, TimeUnit.SECONDS)
                answered = true
            }
            resume
        }
        val started = FakeServer(ROUTES + ("/UserItems/Resume" to held))
        server = started
        val core = Phone.open(InstrumentationRegistry.getInstrumentation().targetContext)
        core.signIn(started.address, USER, PASSWORD)
        // The first start: its Home is kept.
        core.home()
        holding = true
    }

    fun letGo() = letGo.countDown()

    // After the test's own end, which signs out on this server.
    override fun after() {
        letGo.countDown()
        server?.close()
    }
}

/** The Home there when the logo lands (#324), in the real app over the real Rust core. */
class HomeAtOnceOnTheEmulatorTest : StartLogoTest(animations = true) {
    @get:Rule(order = Int.MIN_VALUE)
    val kept = HomeKeptBeforeTheStart()

    /** Where each row's heading on the screen stands, from the top. */
    private fun rows(): Map<String, Float> = listOf("Continue watching", "Next up", "Recently added in Films").mapNotNull { heading ->
        rule.onAllNodes(hasText(heading)).fetchSemanticsNodes().firstOrNull()?.let { heading to it.boundsInRoot.top }
    }.toMap()

    @Test
    fun the_home_is_there_when_the_logo_lands() {
        stopTheClock()
        assertTrue("the logo does not play at a start from the icon", tagged("start-logo"))
        pumpUntil("the Home kept never came under the logo") { shown("Continue watching") }
        at(1400, "landed")
        assertFalse("the logo is still there after its end", tagged("start-logo"))
        assertFalse("the server's Home was not held", kept.answered)
        assertTrue("the Home kept shows no rows", shown("The Quiet Harbour"))
        val before = rows()
        assertTrue("the Home kept lacks rows: $before", before.size >= 2)

        // The server's Home comes: it takes the place of the one kept, no row moved.
        rule.mainClock.autoAdvance = true
        kept.letGo()
        waitFor("the server's Home never came", 20_000) { kept.answered }
        idle()
        SystemClock.sleep(1_000)
        screenshot("fresh")
        assertEquals("a row moved", before, rows())
    }
}
