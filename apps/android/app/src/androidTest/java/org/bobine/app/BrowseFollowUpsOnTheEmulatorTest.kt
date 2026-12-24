package org.bobine.app

import android.app.UiAutomation
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.FILMS
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.HARBOUR
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.LOW_WATER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.PASSWORD
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.ROUTES
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.USER
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.film
import org.bobine.app.BrowseOnTheEmulatorTest.Companion.items
import org.bobine.app.PeopleAndCollectionsOnTheEmulatorTest.Companion.PEOPLE_AND_COLLECTIONS
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the review of the browsing (#196) found, on the real app and the real Rust core over the
 * fake server (#203): the sign-out under way, the Home refreshed, the status bar, the search and
 * its keyboard, the image cache, the pages kept when the system closes the app, and the screens'
 * failures. A screenshot at each moment a reviewer should see.
 */
class BrowseFollowUpsOnTheEmulatorTest : EmulatorTest() {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val images get() = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "images")

    private fun shown(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Waits for [text], and says whether it came: the assertion that follows says what is missing. */
    private fun waitFor(text: String, timeoutMs: Long = 20_000): Boolean {
        runCatching { rule.waitUntil(timeoutMs) { shown(text) } }
        return shown(text)
    }

    private fun waitUntil(timeoutMs: Long = 20_000, condition: () -> Boolean): Boolean {
        runCatching { rule.waitUntil(timeoutMs, condition) }
        return condition()
    }

    private fun tap(text: String) = rule.onAllNodes(hasText(text)).onFirst().performClick()

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        idle()
    }

    /** Signs in to [server]. */
    private fun send(server: FakeServer) {
        waitFor("no sign-in on the screen", 20_000) { tagged("address") }
        rule.onNodeWithTag("address").performTextClearance()
        rule.onNodeWithTag("address").performTextInput(server.address)
        rule.onNodeWithTag("user").performTextInput(USER)
        rule.onNodeWithTag("password").performTextInput(PASSWORD)
        rule.onNodeWithTag("password").performImeAction()
    }

    /** Signs in to [server], and says whether the Home came. */
    private fun signIn(server: FakeServer): Boolean {
        send(server)
        return waitFor("Continue watching")
    }

    private fun signOutFromMenu() {
        rule.onNodeWithTag("menu").performClick()
        rule.onNodeWithTag("sign-out").performClick()
    }

    /** The window, and how much of its edges the bars of [types] take. */
    private fun insets(types: Int): Pair<Rect, Insets?> {
        var window = Rect()
        var insets: Insets? = null
        rule.runOnUiThread {
            val decor = rule.activity.window.decorView
            window = Rect(0, 0, decor.width, decor.height)
            insets = ViewCompat.getRootWindowInsets(decor)?.getInsets(types)
        }
        return window to insets
    }

    private fun keyboardShown(): Boolean {
        var shown = false
        rule.runOnUiThread {
            shown = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return shown
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    /** The next test starts with the screen free to turn again ([EmulatorTest] forgets the token). */
    @After
    fun unfreeze() {
        automation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    @Test
    fun a_sign_out_under_way_is_shown() {
        val answer = CountDownLatch(1)
        // The server takes its time to end the session.
        val slow = ROUTES + ("/Sessions/Logout" to { answer.await(15, TimeUnit.SECONDS); "" })
        FakeServer(slow).use { server ->
            assertTrue("the Home never came", signIn(server))
            signOutFromMenu()
            val said = waitFor("Signing out", timeoutMs = 5_000)
            val left = waitUntil(5_000) { !tagged("home") }
            screenshot("signing-out")
            assertTrue("the sign-out under way shows no mark waiting", tagged("signing-out-mark"))
            val early = tagged("address")
            answer.countDown()
            assertTrue("nothing says a sign-out is under way", said)
            assertTrue("the Home stays open, and its titles can be opened, while signing out", left)
            assertFalse("the sign-in is shown before the server ended the session", early)
            assertTrue("the sign-in never came once the server answered", waitUntil { tagged("address") })
            screenshot("signed-out")
        }
    }

    @Test
    fun the_image_cache_is_cleared_on_sign_out() {
        FakeServer(ROUTES).use { server ->
            assertTrue("the Home never came", signIn(server))
            assertTrue("no poster was kept", waitUntil { images.listFiles().orEmpty().isNotEmpty() })
            signOutFromMenu()
            assertTrue("the sign-in never came", waitUntil { tagged("address") })
            val left = images.listFiles().orEmpty().map { it.name }
            assertTrue("the last account's posters stay on the phone: ${left.size} files", left.isEmpty())
        }
    }

    @Test
    fun the_home_refreshes_on_return() {
        var resume = items(film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
        FakeServer(ROUTES + ("/UserItems/Resume" to { resume })).use { server ->
            assertTrue("the Home never came", signIn(server))
            // Started on another device while a library is open here.
            tap("Films")
            assertTrue("the library never came", waitFor("Copper Sky"))
            resume = items(film(LAMP, "The Northern Lamp", 2019, STARTED), film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
            back()
            val fromPage = waitFor("The Northern Lamp")
            screenshot("back-from-a-page")
            assertTrue("the Home is not asked again on the way back from a page", fromPage)

            // The app left for another, and back.
            resume = items(film(MARSH, "Marsh Hours", 2004, STARTED), LOW_WATER)
            rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            val fromAway = waitFor("Marsh Hours")
            screenshot("back-to-the-app")
            assertTrue("the Home is not asked again when the app comes back", fromAway)
        }
    }

    @Test
    fun pulling_the_home_down_refreshes_it() {
        var resume = items(film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
        FakeServer(ROUTES + ("/UserItems/Resume" to { resume })).use { server ->
            assertTrue("the Home never came", signIn(server))
            resume = items(film(LAMP, "The Northern Lamp", 2019, STARTED), LOW_WATER)
            rule.onNodeWithTag("home").performTouchInput { swipeDown() }
            val pulled = waitFor("The Northern Lamp")
            screenshot("pulled")
            assertTrue("pulling the Home down does not ask it again", pulled)
        }
    }

    /** How often the Home's Continue watching was asked. */
    private fun resumes(server: FakeServer) = server.requests.count { it.contains("/UserItems/Resume") }

    /** Where the Home's list starts on the screen: the pull moves it down with the finger (#346). */
    private fun homeTop() = rule.onNodeWithTag("home").fetchSemanticsNode().boundsInWindow.top

    /** The finger down on the Home, pulled down by [dp] in small steps, still down. */
    private fun pull(dp: Float) {
        val by = with(rule.density) { dp.dp.toPx() }
        rule.onNodeWithTag("home").performTouchInput {
            down(Offset(centerX, top + 40f))
            repeat(10) { moveBy(Offset(0f, by / 10)) }
        }
        idle()
    }

    private fun letGo() {
        rule.onNodeWithTag("home").performTouchInput { up() }
        idle()
    }

    @Test
    fun pulling_a_little_and_letting_go_unwinds_the_mark_and_asks_nothing() {
        FakeServer(ROUTES).use { server ->
            assertTrue("the Home never came", signIn(server))
            SystemClock.sleep(800)
            val top = homeTop()
            val asked = resumes(server)
            pull(60f)
            assertTrue("the page does not move down with the finger: ${homeTop()} from $top", homeTop() > top + 4f)
            screenshot("pulled-a-little")
            letGo()
            assertTrue("the page does not come back up", waitUntil { homeTop() <= top + 0.5f })
            SystemClock.sleep(1_000)
            screenshot("let-go")
            assertTrue("a pull let go too early asks the Home again", resumes(server) == asked)
            val mark = rule.onNodeWithTag("pull-mark", useUnmergedTree = true).fetchSemanticsNode().config
            assertTrue("the mark says something", mark.getOrNull(SemanticsProperties.ContentDescription) == null && mark.getOrNull(SemanticsProperties.Text) == null)
        }
    }

    @Test
    fun pulling_whole_and_letting_go_waits_and_asks_the_home_once() {
        val gate = CountDownLatch(1)
        val held = AtomicBoolean(false)
        var resume = items(film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
        FakeServer(ROUTES + ("/UserItems/Resume" to { if (held.get()) gate.await(30, TimeUnit.SECONDS); resume })).use { server ->
            assertTrue("the Home never came", signIn(server))
            SystemClock.sleep(800)
            val top = homeTop()
            val asked = resumes(server)
            held.set(true)
            resume = items(film(LAMP, "The Northern Lamp", 2019, STARTED), LOW_WATER)
            pull(400f)
            screenshot("pulled-whole")
            letGo()
            // It waits where letting go refreshes, the page down under it, until the Home answers.
            val threshold = with(rule.density) { 80.dp.toPx() }
            assertTrue("the page does not wait under the mark: ${homeTop()} from $top", waitUntil { kotlin.math.abs(homeTop() - top - threshold) < 2f })
            SystemClock.sleep(600)
            screenshot("waiting")
            assertTrue("the Home is not asked while the mark waits", waitUntil { resumes(server) == asked + 1 })
            gate.countDown()
            assertTrue("pulling the Home down does not ask it again", waitFor("The Northern Lamp"))
            assertTrue("the mark does not go up with the page", waitUntil { homeTop() <= top + 0.5f })
            SystemClock.sleep(800)
            screenshot("refreshed")
            assertTrue("the Home is asked more than once: ${resumes(server) - asked}", resumes(server) == asked + 1)
        }
    }

    /** The pull's mark, as drawn: its place moves with the pull. */
    private fun pullMark() = rule.onNodeWithTag("pull-mark", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow

    /** Pulls whole with Continue watching held back, and says where the page and the mark wait: (page's top at rest, page's top, mark). */
    private fun waitingPull(server: FakeServer, held: AtomicBoolean, rest: Float): Pair<Float, androidx.compose.ui.geometry.Rect> {
        val asked = resumes(server)
        held.set(true)
        pull(400f)
        letGo()
        assertTrue("the Home is not asked while the mark waits", waitUntil { resumes(server) == asked + 1 })
        // Material's own move to the threshold, over.
        var last = Float.NaN
        waitUntil { homeTop().let { now -> (now == last && now > rest + 4f).also { last = now } }.also { SystemClock.sleep(100) } }
        return homeTop() to pullMark()
    }

    @Test
    fun the_mark_waits_whole_below_the_status_bar_with_the_featured_picture_on_top() {
        val preferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(SharedHomeLayouts.NAME, android.content.Context.MODE_PRIVATE)
        SharedHomeLayouts(preferences).keep(BottomBarOnTheEmulatorTest.ACCOUNT, HomeLayout(listOf(Slots.FEATURED), hidden = emptySet()))
        val gate = CountDownLatch(1)
        val held = AtomicBoolean(false)
        val resume = items(film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
        FakeServer(ROUTES + BottomBarOnTheEmulatorTest.TOP + ("/UserItems/Resume" to { if (held.get()) gate.await(30, TimeUnit.SECONDS); resume })).use { server ->
            assertTrue("the Home never came", signIn(server))
            assertTrue("the featured picture is not on top", waitUntil { tagged("featured") })
            SystemClock.sleep(800)
            val rest = homeTop()
            val (_, bars) = insets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val inset = (bars?.top ?: 0).toFloat()
            assertTrue("the Home does not start under the status bar: $rest, the inset $inset", inset > 0f && rest < inset)
            val (page, mark) = waitingPull(server, held, rest)
            screenshot("waiting-featured")
            gate.countDown()
            assertTrue("the mark is under the status bar or the cutout: $mark, the inset $inset", mark.top >= inset - 0.5f)
            assertTrue("the mark is not above the page: $mark, the page at $page", mark.bottom <= page + 0.5f)
            assertTrue("the mark is not whole: $mark", mark.height > with(rule.density) { 30.dp.toPx() })
        }
    }

    @Test
    fun the_mark_waits_whole_between_the_title_row_and_the_page() {
        val gate = CountDownLatch(1)
        val held = AtomicBoolean(false)
        val resume = items(film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
        FakeServer(ROUTES + ("/UserItems/Resume" to { if (held.get()) gate.await(30, TimeUnit.SECONDS); resume })).use { server ->
            assertTrue("the Home never came", signIn(server))
            SystemClock.sleep(800)
            val rest = homeTop()
            val (page, mark) = waitingPull(server, held, rest)
            screenshot("waiting-under-the-title")
            gate.countDown()
            assertTrue("the mark goes over the title row: $mark, the page at rest at $rest", mark.top >= rest - 0.5f)
            assertTrue("the mark is not above the page: $mark, the page at $page", mark.bottom <= page + 0.5f)
        }
    }

    @Test
    fun a_refresh_that_fails_goes_too_and_the_page_keeps_what_it_showed() {
        val failing = AtomicBoolean(false)
        val resume = items(film(HARBOUR, "The Quiet Harbour", 1998, STARTED), LOW_WATER)
        FakeServer(ROUTES + ("/UserItems/Resume" to { if (failing.get()) Status(500) else resume })).use { server ->
            assertTrue("the Home never came", signIn(server))
            SystemClock.sleep(800)
            val top = homeTop()
            val asked = resumes(server)
            failing.set(true)
            pull(400f)
            assertTrue("the page does not move down with the finger: ${homeTop()} from $top", homeTop() > top + 4f)
            letGo()
            assertTrue("the Home is not asked", waitUntil { resumes(server) > asked })
            assertTrue("the mark does not go when the refresh fails", waitUntil { homeTop() <= top + 0.5f })
            SystemClock.sleep(800)
            screenshot("failed")
            assertTrue("a failed refresh loses what the Home showed", waitFor("The Quiet Harbour"))
        }
    }

    @Test
    fun the_status_bar_is_light_on_the_dark_ground() {
        FakeServer(ROUTES).use { server ->
            assertTrue("the Home never came", signIn(server))
            screenshot("home")
            var dark = true
            rule.runOnUiThread {
                dark = WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView).isAppearanceLightStatusBars
            }
            assertFalse("the status bar's clock and icons are dark on the dark ground", dark)
        }
    }

    @Test
    fun the_more_menu_stays_clear_of_the_navigation_bar_in_landscape() {
        // Three buttons, the bar on a side in landscape; the phone's own mode is put back after.
        val before = shell("cmd overlay list").lines().firstOrNull { it.contains("[x]") && it.contains("navbar") }
            ?.substringAfter("]")?.trim()
        shell("cmd overlay enable-exclusive --category $THREE_BUTTONS")
        try {
            automation.setRotation(UiAutomation.ROTATION_FREEZE_90)
            FakeServer(ROUTES).use { server ->
                assertTrue("the Home never came", signIn(server))
                waitUntil(10_000) { insets(0).first.let { it.width() > it.height() } }
                SystemClock.sleep(1_000)
                screenshot("landscape")
                val menu = rule.onNodeWithTag("menu").fetchSemanticsNode().boundsInWindow
                val (window, bars) = insets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                val right = window.right - (bars?.right ?: 0)
                val left = bars?.left ?: 0
                assertTrue(
                    "the More menu (${menu.left}..${menu.right}) is under a bar: the screen is clear from $left to $right",
                    menu.left >= left && menu.right <= right,
                )
            }
        } finally {
            if (before != null) shell("cmd overlay enable-exclusive --category $before") else shell("cmd overlay disable $THREE_BUTTONS")
        }
    }

    /** [page] scrolled to its very end: [last], its last element, shows above the bottom bar and the navigation's buttons. */
    private fun endsClear(page: String, last: SemanticsMatcher) {
        rule.onNodeWithTag(page).performScrollToNode(last)
        repeat(3) {
            rule.onNodeWithTag(page).performTouchInput { swipeUp() }
            idle()
        }
        SystemClock.sleep(800)
        screenshot(page)
        val end = rule.onAllNodes(last).onFirst().fetchSemanticsNode().boundsInRoot.bottom
        val bar = rule.onNodeWithTag("places").fetchSemanticsNode().boundsInRoot.top
        val (window, navigation) = insets(WindowInsetsCompat.Type.navigationBars())
        val buttons = window.bottom - (navigation?.bottom ?: 0)
        assertTrue("the end of the $page page ($end) is under the bottom bar ($bar)", end <= bar + 0.5f)
        assertTrue("the end of the $page page ($end) is under the navigation's buttons ($buttons)", end <= buttons + 0.5f)
    }

    @Test
    fun nothing_hides_behind_the_three_buttons() {
        // Three buttons; the phone's own mode is put back after.
        val before = shell("cmd overlay list").lines().firstOrNull { it.contains("[x]") && it.contains("navbar") }
            ?.substringAfter("]")?.trim()
        shell("cmd overlay enable-exclusive --category $THREE_BUTTONS")
        try {
            FakeServer(ROUTES + PEOPLE_AND_COLLECTIONS).use { server ->
                assertTrue("the Home never came", signIn(server))
                val tall = (48 * InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density).toInt()
                assertTrue("the three buttons never showed", waitUntil(10_000) { (insets(WindowInsetsCompat.Type.navigationBars()).second?.bottom ?: 0) >= tall })

                tap("The Quiet Harbour")
                assertTrue("the film's page never came", waitFor("4K HDR10"))
                endsClear("film", hasTestTag("cast"))

                rule.onNodeWithTag("in-collection").performScrollTo()
                tap("In this collection")
                assertTrue("the collection's page never came", waitFor("A lighthouse, a return, and the lights that follow."))
                endsClear("collection", hasText("Harbour Lights"))
                back()

                assertTrue("Back from the collection does not go to the film", waitFor("4K HDR10"))
                rule.onNodeWithTag("cast").performScrollTo()
                tap("Tomas Brell")
                assertTrue("the person's page never came", waitUntil { tagged("person-name") && shown("Northbound") })
                endsClear("person", hasText("Tidewater"))
                back()
                assertTrue("Back from the person does not go to the film", waitFor("4K HDR10"))
                back()

                assertTrue("Back does not go to the Home", waitFor("Continue watching"))
                tap("Series")
                assertTrue("the series' library never came", waitFor("Glass Orchard"))
                rule.onAllNodes(hasText("Tidewater") and hasAnyAncestor(hasTestTag("grid"))).onFirst().performClick()
                assertTrue("the series' page never came", waitUntil { tagged("series") && shown("2. Bell Tower") })
                endsClear("series", hasText("2. Bell Tower"))
            }
        } finally {
            if (before != null) shell("cmd overlay enable-exclusive --category $before") else shell("cmd overlay disable $THREE_BUTTONS")
        }
    }

    @Test
    fun the_search_keeps_its_results_above_the_keyboard() {
        FakeServer(ROUTES).use { server ->
            assertTrue("the Home never came", signIn(server))
            rule.onNodeWithTag("place-search").performClick()
            rule.onNodeWithTag("search-field").performTextInput("harb")
            assertTrue("the search finds nothing", waitFor("Harbour Lights"))
            val keyboard = waitUntil(10_000) { keyboardShown() }
            SystemClock.sleep(800)
            screenshot("keyboard")
            assertTrue("the keyboard did not open for the search", keyboard)
            val grid = rule.onNodeWithTag("grid").fetchSemanticsNode().boundsInWindow
            val (window, ime) = insets(WindowInsetsCompat.Type.ime())
            val top = window.bottom - (ime?.bottom ?: 0)
            assertTrue("the keyboard (from $top) covers the results (to ${grid.bottom})", grid.bottom <= top + 1)

            // A title opened from the results, and back: the keyboard stays closed.
            tap("The Quiet Harbour")
            assertTrue("the film's page never came", waitFor("4K HDR10"))
            back()
            waitFor("Harbour Lights")
            SystemClock.sleep(1_500)
            screenshot("back-from-a-title")
            assertFalse("the keyboard opens again on the way back from a title", keyboardShown())
        }
    }

    @Test
    fun the_pages_survive_the_app_being_closed_by_the_system() {
        FakeServer(ROUTES).use { server ->
            assertTrue("the Home never came", signIn(server))
            tap("Films")
            assertTrue("the library never came", waitFor("Copper Sky"))
            tap("The Quiet Harbour")
            assertTrue("the film's page never came", waitFor("4K HDR10"))
            // As after the system closed it, or a change of font size or language: the activity
            // is made again from its saved state.
            rule.activityRule.scenario.recreate()
            val film = waitFor("4K HDR10")
            screenshot("film-again")
            assertTrue("the app opens on the Home again, not on the film's page", film)
            back()
            assertTrue("Back from the film does not go to its library", waitFor("Copper Sky"))
            back()
            assertTrue("Back from the library does not go to the Home", waitFor("Continue watching"))
        }
    }

    @Test
    fun a_failed_load_shows_why_and_try_again_loads_it() {
        var down = true
        val resume = ROUTES.getValue("/UserItems/Resume")
        FakeServer(ROUTES + ("/UserItems/Resume" to { if (down) Status(500) else resume })).use { server ->
            send(server)
            val failed = waitFor("Try again")
            screenshot("failed")
            assertTrue("a Home that failed shows no Try again", failed)
            down = false
            tap("Try again")
            val home = waitFor("Continue watching")
            screenshot("tried-again")
            assertTrue("Try again does not load the Home", home)
        }
    }

    @Test
    fun an_empty_library_says_so() {
        FakeServer(ROUTES + ("/Items?ParentId=$FILMS" to items())).use { server ->
            assertTrue("the Home never came", signIn(server))
            tap("Films")
            val empty = waitFor("This library is empty.")
            screenshot("empty")
            assertTrue("an empty library does not say so", empty)
        }
    }

    @Test
    fun a_revoked_token_goes_back_to_the_sign_in() {
        var revoked = false
        val films = ROUTES.getValue("/Items?ParentId=$FILMS")
        FakeServer(ROUTES + ("/Items?ParentId=$FILMS" to { if (revoked) Status(401) else films })).use { server ->
            assertTrue("the Home never came", signIn(server))
            // The token is revoked on the server while the app is open.
            revoked = true
            tap("Films")
            val signIn = waitUntil { tagged("address") }
            screenshot("signed-out")
            assertTrue("a revoked token does not go back to the sign-in", signIn)
        }
    }

    private companion object {
        const val THREE_BUTTONS = "com.android.internal.systemui.navbar.threebutton"
        const val LAMP = "f0000000000000000000000000000004"
        const val MARSH = "f0000000000000000000000000000005"
        /** Started elsewhere: what puts a film in Continue watching. */
        const val STARTED = ""","UserData":{"PlaybackPositionTicks":12000000000,"Played":false}"""
    }
}
