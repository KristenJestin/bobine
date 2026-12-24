package org.bobine.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The app offers its next version (#242), against a fake GitHub (invented versions, never the real
 * one), a fake package manager and a fake installer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(UpdateMemory.NAME, Context.MODE_PRIVATE)
    private val memory = UpdateMemory(preferences)
    private val folder = File(context.cacheDir, "update-test")
    private val github = FakeGitHub()
    private val packages = FakePackages()
    private val installer = FakeInstaller()
    private val installs get() = installer.installs
    private var now = T0

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun startAfresh() {
        preferences.edit().clear().commit()
        folder.deleteRecursively()
    }

    private fun model(installed: String = BETA_43) = UpdateModel(
        AppVersion.parse(installed)!!,
        GitHub(github, "Bobine/$installed"),
        packages,
        installer,
        memory,
        folder,
        scope,
        Dispatchers.Unconfined,
    ) { now }.apply {
        // In front, as the app is when its card is used.
        resumed()
    }

    private fun v(text: String) = AppVersion.parse(text) ?: error("$text is no version")

    private fun offered(model: UpdateModel): AppVersion? = (model.state as? UpdateState.Offered)?.release?.version

    @Test
    fun a_newer_beta_is_offered_to_a_beta_not_to_a_release() {
        val listing = listing(release("v0.3.0-beta.44"), release("v0.2.0"), release("v0.3.0-beta.43"))
        assertEquals("a beta is offered the next beta", v("0.3.0-beta.44"), newestOf(v(BETA_43), listing)?.version)
        assertNull("a release is offered no beta", newestOf(v("0.2.0"), listing))
        val released = listing(release("v0.3.0-beta.44"), release("v0.3.0"), release("v0.2.0"))
        assertEquals("a release is offered the next release", v("0.3.0"), newestOf(v("0.2.0"), released)?.version)
        assertEquals("a beta is offered the release of its version", v("0.3.0"), newestOf(v(BETA_43), released)?.version)

        github.listing = listing
        val beta = model()
        beta.start()
        assertEquals("the card offers the next beta", v("0.3.0-beta.44"), offered(beta))
        preferences.edit().clear().commit()
        val release = model("0.2.0")
        release.start()
        assertEquals("a release's card stays hidden", UpdateState.Hidden, release.state)
    }

    @Test
    fun beta_10_is_newer_than_beta_9() {
        assertTrue(v("0.3.0-beta.10") > v("0.3.0-beta.9"))
        assertTrue(v("0.3.0-beta.9") < v("0.3.0"))
        assertTrue(v("0.3.0") < v("0.3.1-beta.1"))
        assertTrue(v("0.10.0") > v("0.9.0"))
        assertEquals(0, v("0.3.0-beta.10").compareTo(v("0.3.0-beta.10")))
        val listing = listing(release("v0.3.0-beta.9"), release("v0.3.0-beta.10"), release("v0.3.0-beta.8"))
        assertEquals(v("0.3.0-beta.10"), newestOf(v("0.3.0-beta.2"), listing)?.version)
    }

    @Test
    fun an_alpha_is_never_offered_and_never_looks() {
        val listing = listing(release("v0.4.0-alpha.feat-46-packages.4"), release("v0.3.0-beta.44"))
        assertEquals(v("0.3.0-beta.44"), newestOf(v(BETA_43), listing)?.version)
        assertNull("an alpha's build follows nothing", newestOf(v("0.3.0-alpha.feat-46-packages.1"), listing))
        assertNull("a local build follows nothing", newestOf(v("0.0.0-local"), listing))
        assertNull("a tag that is no version is passed over", newestOf(v(BETA_43), listing(release("sources-libmpv-1.0.0"))))
    }

    @Test
    fun a_release_without_an_apk_is_not_offered() {
        val listing = listing(release("v0.3.0-beta.45", apk = false), release("v0.3.0-beta.44"))
        assertEquals("the last one with its APK", v("0.3.0-beta.44"), newestOf(v(BETA_43), listing)?.version)
        assertNull(newestOf(v(BETA_43), listing(release("v0.3.0-beta.44", apk = false))))
        assertNull("a draft is not offered", newestOf(v(BETA_43), listing(release("v0.3.0-beta.44", draft = true))))
        assertNull(
            "an APK served elsewhere than GitHub is not offered",
            newestOf(v(BETA_43), listing(release("v0.3.0-beta.44", url = "https://example.org/bobine-0.3.0-beta.44.apk"))),
        )
    }

    @Test
    fun the_card_hidden_for_a_version_comes_back_for_the_next_one() {
        github.listing = listing(release("v0.3.0-beta.44"))
        val first = model()
        first.start()
        assertEquals(v("0.3.0-beta.44"), offered(first))
        first.dismiss()
        assertEquals(UpdateState.Hidden, first.state)

        now += CHECK_EVERY_MS
        val again = model()
        again.start()
        assertEquals("hidden until the next version", UpdateState.Hidden, again.state)

        now += CHECK_EVERY_MS
        github.listing = listing(release("v0.3.0-beta.45"), release("v0.3.0-beta.44"))
        val next = model()
        next.start()
        assertEquals("the next version shows the card again", v("0.3.0-beta.45"), offered(next))
    }

    @Test
    fun no_check_is_made_more_than_once_in_six_hours_except_when_asked() {
        github.listing = listing(release("v0.3.0-beta.44"))
        model().start()
        assertEquals(1, github.listings)

        now += CHECK_EVERY_MS - 60_000
        val later = model()
        later.start()
        assertEquals("no look within six hours", 1, github.listings)
        assertEquals("the release found is offered still", v("0.3.0-beta.44"), offered(later))

        later.check()
        assertEquals("asked, it looks", 2, github.listings)

        now += 60_000
        model().start()
        assertEquals("the six hours count from the last look", 2, github.listings)
        now += CHECK_EVERY_MS
        model().start()
        assertEquals("six hours later, it looks", 3, github.listings)
    }

    @Test
    fun asked_it_says_when_nothing_is_newer_or_github_cannot_be_read() {
        github.listing = listing(release("v0.3.0-beta.43"))
        val model = model()
        model.check()
        assertEquals(UpdateState.UpToDate(v(BETA_43)), model.state)
        github.listing = null
        model.check()
        assertEquals(UpdateState.CheckFailed(GITHUB_UNREACHABLE), model.state)

        // Not asked, a failure says nothing.
        now += CHECK_EVERY_MS
        val quiet = model()
        quiet.start()
        assertEquals(UpdateState.Hidden, quiet.state)
    }

    @Test
    fun an_apk_signed_by_another_key_is_never_installed() {
        assertEquals(NOT_BOBINE, vet(bobine(CODE_44, signers = setOf(OTHER_KEY)), INSTALLED))
        assertEquals("a second signer is not the same signature", NOT_BOBINE, vet(bobine(CODE_44, signers = setOf(OUR_KEY, OTHER_KEY)), INSTALLED))
        assertEquals("an APK with no signer", NOT_BOBINE, vet(bobine(CODE_44, signers = emptySet()), INSTALLED))
        assertEquals("an APK that cannot be read", NOT_BOBINE, vet(null, INSTALLED))
        assertEquals("the installed app that cannot be read", NOT_BOBINE, vet(bobine(CODE_44), null))
        assertNull("Bobine's next version, signed by its key", vet(bobine(CODE_44), INSTALLED))

        packages.archived = bobine(CODE_44, signers = setOf(OTHER_KEY))
        val model = offering()
        model.update()
        assertEquals(UpdateState.Refused(model.release(), NOT_BOBINE), model.state)
        assertTrue("installed", installs.isEmpty())
        assertTrue("the file is kept", folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun an_apk_of_another_package_is_never_installed() {
        assertEquals(NOT_BOBINE, vet(Identity("org.example.other", CODE_44, setOf(OUR_KEY)), INSTALLED))
        packages.archived = Identity("org.example.other", CODE_44, setOf(OUR_KEY))
        val model = offering()
        model.update()
        assertEquals(UpdateState.Refused(model.release(), NOT_BOBINE), model.state)
        assertTrue(installs.isEmpty())
    }

    @Test
    fun an_apk_of_a_lower_version_code_is_never_installed() {
        assertEquals(NOT_NEWER, vet(bobine(CODE_43 - 1), INSTALLED))
        assertEquals("the same version code", NOT_NEWER, vet(bobine(CODE_43), INSTALLED))
        packages.archived = bobine(CODE_43 - 1)
        val model = offering()
        model.update()
        assertEquals(UpdateState.Refused(model.release(), NOT_NEWER), model.state)
        assertTrue(installs.isEmpty())
        assertTrue("the file is kept", folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun the_strip_hides_while_a_film_is_open_and_never_leaves_as_it_starts_again() {
        github.apk = { Cutting(APK, at = APK.size / 2) }
        val model = offering()
        model.watching(true)
        assertTrue("a film open, the strip hides", model.filmOpen)
        model.watching(false)
        assertFalse(model.filmOpen)
        model.update()
        assertTrue("cut, it stays", onHome(model.state))
        assertEquals(0.5f, model.progress, 0.01f)
        assertEquals("the arc stays where it stopped", 180f, stripPose(model.state, model.progress, null).sweep, 2f)
        github.apk = { ByteArrayInputStream(APK) }
        model.update()
        assertTrue("Try again, it stays", onHome(model.state))

        // The cross: this version is not offered again on the Home.
        val hidden = offering()
        hidden.dismiss()
        assertFalse(onHome(hidden.state))
        hidden.start()
        assertFalse("offered again", onHome(hidden.state))
    }

    @Test
    fun a_download_cut_in_the_middle_says_so_and_starts_again() {
        github.apk = { Cutting(APK, at = APK.size / 2) }
        val model = offering()
        model.update()
        assertEquals(UpdateState.Failed(model.release(), DOWNLOAD_CUT), model.state)
        assertTrue("half a file is kept", folder.listFiles().isNullOrEmpty())

        // A server that closes before the end, without an error, is a cut too.
        github.apk = { ByteArrayInputStream(APK.copyOf(APK.size / 3)) }
        model.update()
        assertEquals(UpdateState.Failed(model.release(), DOWNLOAD_CUT), model.state)

        github.apk = { ByteArrayInputStream(APK) }
        model.update()
        assertEquals("Try again downloads it whole", UpdateState.Installing(model.release()), model.state)
        assertEquals(1, installs.size)
        assertTrue("the APK installed is the release's", installs[0].contentEquals(APK))
        assertEquals(1f, model.progress)
    }

    @Test
    fun a_file_larger_than_the_release_is_refused() {
        github.apk = { ByteArrayInputStream(APK + ByteArray(10)) }
        val model = offering()
        model.update()
        assertEquals(UpdateState.Refused(model.release(), NOT_BOBINE), model.state)
        assertTrue(installs.isEmpty())
        assertTrue(folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun redirects_stay_on_github_over_https() {
        github.listing = listing(release("v0.3.0-beta.44"))
        val model = offering()
        model.update()
        assertEquals("the asset's redirect is followed", UpdateState.Installing(model.release()), model.state)
        assertEquals(listOf(RELEASES_URL, DOWNLOAD_URL, ASSET_URL), github.asked)

        val refused = listOf(
            "http://release-assets.githubusercontent.com/apk/44",
            "https://example.org/apk/44",
            "https://release-assets.githubusercontent.com.example.org/apk/44",
            "https://release-assets.githubusercontent.com:8443/apk/44",
            "https://someone@release-assets.githubusercontent.com/apk/44",
        )
        for (elsewhere in refused) {
            github.asked.clear()
            github.redirect = elsewhere
            try {
                follow(github, DOWNLOAD_URL, AGENT, "application/octet-stream").close()
                fail("followed to $elsewhere")
            } catch (e: IOException) {
                assertEquals("$elsewhere was asked", listOf(DOWNLOAD_URL), github.asked)
            }
        }

        github.asked.clear()
        github.redirect = DOWNLOAD_URL
        try {
            follow(github, DOWNLOAD_URL, AGENT, "application/octet-stream").close()
            fail("a redirect to itself was followed for ever")
        } catch (e: IOException) {
            assertEquals("redirects followed", MAX_REDIRECTS + 1, github.asked.size)
        }
        try {
            follow(github, "http://api.github.com/repos", AGENT, "application/json").close()
            fail("http was asked")
        } catch (e: IOException) {
            assertEquals(MAX_REDIRECTS + 1, github.asked.size)
        }
    }

    @Test
    fun the_request_says_bobine_and_its_version_and_nothing_else() {
        val model = offering()
        model.update()
        assertEquals(setOf(AGENT), github.agents)
        assertTrue("asked: ${github.asked}", github.asked.all { URL(it).protocol == "https" && URL(it).host in GITHUB_HOSTS })
    }

    @Test
    fun the_permission_to_install_is_explained_before_its_page() {
        packages.allowed = false
        val model = offering()
        model.update()
        assertEquals(UpdateState.Permission(model.release()), model.state)
        assertEquals("nothing downloaded before it is allowed", listOf(RELEASES_URL), github.asked)
        model.resumed()
        assertEquals("back without allowing it", UpdateState.Permission(model.release()), model.state)
        packages.allowed = true
        model.resumed()
        assertEquals("allowed, the update goes on", UpdateState.Installing(model.release()), model.state)
    }

    @Test
    fun the_installer_s_answer_shows_on_the_card() {
        val model = offering()
        model.update()
        model.outcome(installer.session, InstallOutcome.Cancelled)
        assertEquals("cancelled, the update is offered again", UpdateState.Offered(model.release()), model.state)
        assertTrue("the APK is removed", folder.listFiles().isNullOrEmpty())
        model.update()
        model.outcome(installer.session, InstallOutcome.Failed)
        assertEquals(UpdateState.Failed(model.release(), NOT_INSTALLED), model.state)
        model.update()
        model.outcome(installer.session, InstallOutcome.Installed)
        assertEquals(UpdateState.Hidden, model.state)
        assertTrue(folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun the_apk_is_removed_at_the_next_start() {
        folder.mkdirs()
        File(folder, "bobine-0.3.0-beta.44.apk").writeBytes(APK)
        model().start()
        assertTrue("left: ${folder.list()?.toList()}", folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun the_installer_s_page_opens_again_when_the_app_comes_back() {
        val model = offering()
        model.update()
        var opened = 0
        // Asked while the app is in the background: Android would block it.
        model.paused()
        model.asks(installer.session) { opened++ }
        assertEquals(UpdateState.Installing(model.release(), asks = true), model.state)
        assertEquals("not opened in the background", 0, opened)
        model.resumed()
        assertEquals("back in the app, it opens", 1, opened)
        model.proceed()
        assertEquals("Continue opens it", 2, opened)
        model.asks(installer.session + 1) { opened += 10 }
        assertEquals("another session's page is not ours", 2, opened)

        model.check()
        assertEquals("Check for updates works from there", v("0.3.0-beta.44"), offered(model))
        assertEquals("its session is given up", listOf(installer.session), installer.abandoned)
        assertTrue("its APK is removed", folder.listFiles().isNullOrEmpty())
        model.resumed()
        assertEquals("a session given up never opens again", 2, opened)
    }

    @Test
    fun the_installers_window_accepted_never_opens_again() {
        val model = offering()
        model.update()
        var opened = 0
        model.asks(installer.session) { opened++ }
        assertEquals(1, opened)
        // Update pressed in the window: the app comes back, and Android installs without a word yet.
        model.paused()
        model.resumed()
        assertEquals("opened once", 1, opened)
        assertTrue("the card says it installs", model.state is UpdateState.Installing)
        model.outcome(installer.session, InstallOutcome.Installed)
        assertEquals(1, opened)
    }

    @Test
    fun the_installers_window_blocked_in_the_background_opens_once_back_in_the_app() {
        val model = offering()
        model.update()
        var opened = 0
        model.paused()
        model.asks(installer.session) { opened++ }
        // Told twice it is back (two cards, or two screens): the window opens once.
        model.resumed()
        model.resumed()
        assertEquals(1, opened)
        model.paused()
        model.resumed()
        assertEquals("shown, it is not opened again", 1, opened)
    }

    @Test
    fun a_window_left_opens_again_on_continue_only() {
        val model = offering()
        model.update()
        var opened = 0
        model.asks(installer.session) { opened++ }
        // Left without an answer: Home, or a tap beside it.
        model.paused()
        model.resumed()
        assertEquals("not opened again by itself", 1, opened)
        assertEquals("the card offers Continue", UpdateState.Installing(model.release(), asks = true), model.state)
        model.proceed()
        assertEquals("Continue opens it", 2, opened)
        model.paused()
        model.resumed()
        assertEquals(2, opened)
    }

    @Test
    fun cancelled_the_update_is_offered_again() {
        val model = offering()
        model.update()
        var opened = 0
        model.asks(installer.session) { opened++ }
        model.paused()
        model.resumed()
        model.outcome(installer.session, InstallOutcome.Cancelled)
        assertEquals(UpdateState.Offered(model.release()), model.state)
        assertEquals("Cancel never opens it again", 1, opened)
    }

    @Test
    fun a_second_update_after_a_window_left_opens_one_again() {
        val model = offering()
        var opened = 0
        model.update()
        model.asks(installer.session) { opened++ }
        model.paused()
        model.resumed()
        // Left, then given up by Android: Update again opens a new window.
        model.outcome(installer.session, InstallOutcome.Cancelled)
        model.update()
        model.asks(installer.session) { opened++ }
        assertEquals(2, opened)
        model.paused()
        model.resumed()
        // Left again, then given up by a look: Update once more opens one.
        model.check()
        model.update()
        model.asks(installer.session) { opened++ }
        assertEquals(3, opened)
        assertEquals(UpdateState.Installing(model.release(), asks = true), model.state)
    }

    @Test
    fun back_from_the_permission_the_update_goes_on_once() {
        packages.allowed = false
        val model = offering()
        model.update()
        assertEquals(UpdateState.Permission(model.release()), model.state)
        model.paused()
        packages.allowed = true
        // Told twice it is back (two cards, or two screens): one download, one installation.
        model.resumed()
        model.resumed()
        assertEquals(UpdateState.Installing(model.release()), model.state)
        assertEquals(1, installs.size)
    }

    @Test
    fun an_earlier_sessions_word_never_stops_this_installation() {
        val model = offering()
        var opened = 0
        // Both come before the installer has given this session's number.
        installer.during = { id ->
            model.outcome(id - 1, InstallOutcome.Cancelled)
            model.asks(id) { opened++ }
        }
        model.update()
        assertEquals(UpdateState.Installing(model.release(), asks = true), model.state)
        assertEquals("this session's window opens", 1, opened)
        model.outcome(installer.session - 1, InstallOutcome.Failed)
        assertEquals("an earlier session's word later neither", UpdateState.Installing(model.release(), asks = true), model.state)
        model.outcome(installer.session, InstallOutcome.Cancelled)
        assertEquals(UpdateState.Offered(model.release()), model.state)
    }

    @Test
    fun an_old_beta_deleted_goes_on_with_the_newest() {
        val model = offering()
        github.assetGone = true
        github.listing = listing(release("v0.3.0-beta.45"), release("v0.3.0-beta.44"))
        model.update()
        assertEquals("one press installs the newest", UpdateState.Installing(model.release()), model.state)
        assertEquals(v("0.3.0-beta.45"), model.release().version)
        assertEquals(1, installs.size)
    }

    @Test
    fun a_window_that_cannot_open_is_said_and_continue_opens_it() {
        val model = offering()
        model.update()
        var opened = 0
        var opens = false
        model.asks(installer.session) {
            if (!opens) throw IllegalStateException("no activity in front")
            opened++
        }
        assertEquals(UpdateState.Installing(model.release(), asks = true, why = WINDOW_UNOPENED), model.state)
        opens = true
        model.proceed()
        assertEquals(1, opened)
        assertEquals(UpdateState.Installing(model.release(), asks = true), model.state)
    }

    @Test
    fun the_installers_window_opens_from_the_activity_in_its_task() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val page = Intent("android.content.pm.action.CONFIRM_INSTALL")
        openFrom(activity, page)
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("started from the activity", started)
        assertEquals(page.action, started.action)
        assertEquals("no task of its own", 0, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            openFrom(null, page)
            fail("no activity in front, and nothing said")
        } catch (expected: IllegalStateException) {
        }
    }

    @Test
    fun another_session_s_result_is_ignored() {
        val model = offering()
        model.update()
        model.outcome(installer.session + 1, InstallOutcome.Installed)
        assertEquals(UpdateState.Installing(model.release()), model.state)
        model.outcome(installer.session, InstallOutcome.Cancelled)
        assertEquals(UpdateState.Offered(model.release()), model.state)
    }

    @Test
    fun the_cross_while_installing_gives_the_session_up() {
        val model = offering()
        model.update()
        model.dismiss()
        assertEquals(UpdateState.Hidden, model.state)
        assertEquals(listOf(installer.session), installer.abandoned)
        assertTrue(folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun a_start_gives_up_the_sessions_left() {
        model().start()
        assertEquals(1, installer.abandonedAll)
    }

    @Test
    fun a_look_that_fails_at_a_start_still_offers_the_release_found() {
        github.listing = listing(release("v0.3.0-beta.44"))
        model().start()
        now += CHECK_EVERY_MS
        github.listing = null
        val offline = model()
        offline.start()
        assertEquals(v("0.3.0-beta.44"), offered(offline))
    }

    @Test
    fun a_version_no_longer_there_says_so_and_looks_again() {
        val alone = offering()
        github.assetGone = true
        val looks = github.listings
        alone.update()
        assertEquals(UpdateState.Refused(alone.release(), GONE), alone.state)
        assertEquals("it looked again", looks + 1, github.listings)
    }

    @Test
    fun a_list_of_releases_over_8_mb_is_not_read() {
        github.listing = "[" + " ".repeat(GitHub.MAX_LISTING) + "]"
        val model = model()
        model.check()
        assertEquals(UpdateState.CheckFailed(GITHUB_UNREACHABLE), model.state)
        github.listing = "[" + " ".repeat(GitHub.MAX_LISTING - 2) + "]"
        model.check()
        assertEquals("8 MB is still read", UpdateState.UpToDate(v(BETA_43)), model.state)
    }

    // #328: the update installs without Android's window where it can.

    @Test
    fun android_asks_all_the_same() {
        installer.quiet = true
        val model = offering()
        model.update()
        assertEquals(UpdateState.Installing(model.release(), quiet = true), model.state)
        var opened = 0
        model.asks(installer.session) { opened++ }
        assertEquals("its window opens", 1, opened)
        assertEquals(UpdateState.Installing(model.release(), asks = true, quiet = true), model.state)
        assertEquals("Continue", updateAction(model.state))
        model.paused()
        model.resumed()
        assertEquals("once", 1, opened)
        model.proceed()
        assertEquals("Continue opens it again", 2, opened)
    }

    @Test
    fun nothing_is_installed_without_the_press() {
        installer.quiet = true
        github.listing = listing(release("v0.3.0-beta.44"))
        val model = model()
        model.start()
        model.watching(true)
        model.watching(false)
        model.paused()
        model.resumed()
        assertEquals("only offered", v("0.3.0-beta.44"), offered(model))
        assertEquals("nothing downloaded", listOf(RELEASES_URL), github.asked)
        assertTrue("nothing installed", installs.isEmpty())
        assertNull("nothing marked", memory.replacing)
    }

    @Test
    fun a_film_is_never_cut() {
        installer.quiet = true
        val model = offering()
        model.watching(true)
        model.update()
        assertEquals("the download ended while the film plays", UpdateState.Waiting(model.release()), model.state)
        assertTrue("nothing installed while it plays", installs.isEmpty())
        assertEquals(WAITS_FOR_THE_FILM, updateLine(model.state, 1f)?.first)
        assertNull("nothing to press", updateAction(model.state))
        model.update()
        model.watching(true)
        assertTrue("still nothing", installs.isEmpty())
        model.watching(false)
        assertEquals("the film closed, it installs", UpdateState.Installing(model.release(), quiet = true), model.state)
        assertEquals(1, installs.size)
        assertTrue("the APK downloaded", installs[0].contentEquals(APK))
        model.outcome(installer.session, InstallOutcome.Cancelled)

        // The cross while it waits: nothing is installed once the film is closed.
        val hidden = offering()
        hidden.watching(true)
        hidden.update()
        hidden.dismiss()
        hidden.watching(false)
        assertEquals(UpdateState.Hidden, hidden.state)
        assertEquals(1, installs.size)
        assertTrue("its APK is removed", folder.listFiles().isNullOrEmpty())
    }

    @Test
    fun the_card_tells_the_truth() {
        installer.quiet = true
        val model = offering()
        model.update()
        assertEquals("Android asked nothing", CLOSES_TO_UPDATE to false, updateLine(model.state, 1f))
        model.asks(installer.session) {}
        assertEquals("Android asks", ASKS_TO_CONFIRM to false, updateLine(model.state, 1f))
        model.outcome(installer.session, InstallOutcome.Cancelled)

        // Android 10 and 11 always ask: the card never says it closes.
        installer.quiet = false
        model.update()
        assertEquals(ASKS_TO_CONFIRM to false, updateLine(model.state, 1f))
    }

    @Test
    fun the_way_back_is_marked_before_the_commit() {
        installer.quiet = true
        val model = offering()
        var marked: AppVersion? = null
        installer.during = { marked = UpdateMemory(preferences).replacing }
        model.update()
        assertEquals("kept before Android has it", v("0.3.0-beta.44"), marked)
        assertEquals("kept for the next version", v("0.3.0-beta.44"), UpdateMemory(preferences).replacing)
    }

    @Test
    fun a_failure_is_said_and_drops_the_mark() {
        installer.quiet = true
        val model = offering()
        model.update()
        assertEquals("marked", v("0.3.0-beta.44"), memory.replacing)
        model.outcome(installer.session, InstallOutcome.Failed)
        assertEquals(UpdateState.Failed(model.release(), NOT_INSTALLED), model.state)
        assertEquals("Try again", updateAction(model.state))
        assertNull("no mark left", memory.replacing)

        model.update()
        model.outcome(installer.session, InstallOutcome.Cancelled)
        assertNull("cancelled, no mark left", memory.replacing)

        installer.fails = true
        model.update()
        assertEquals(UpdateState.Failed(model.release(), NOT_INSTALLED), model.state)
        assertNull("the session not written, no mark left", memory.replacing)

        installer.fails = false
        model.update()
        model.dismiss()
        assertNull("the cross, no mark left", memory.replacing)
    }

    @Test
    fun killed_during_the_installation_the_next_start_is_right() {
        // Android did not install it, and the old version starts again.
        memory.replacing = v("0.3.0-beta.44")
        model().start()
        assertNull(memory.replacing)
        // The new version starts before Android told it it was replaced: the mark is its own.
        memory.replacing = v("0.3.0-beta.44")
        model("0.3.0-beta.44").start()
        assertEquals(v("0.3.0-beta.44"), memory.replacing)
    }

    @Test
    fun the_way_back_says_bobine_is_up_to_date() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        memory.replacing = v("0.3.0-beta.44")
        UpdatedNotice.replaced(context, "0.3.0-beta.44")
        assertEquals("one notification", 1, notifications.size)
        val shown = notifications.single()
        assertEquals(UpdatedNotice.TITLE, shown.extras.getString(Notification.EXTRA_TITLE))
        assertTrue("with its version", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("0.3.0-beta.44"))
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(shown.channelId)
        assertEquals("quiet", NotificationManager.IMPORTANCE_LOW, channel.importance)
        val tap = shadowOf(shown.contentIntent).savedIntent
        assertEquals("a tap opens the app", MainActivity::class.java.name, tap.component?.className)
        assertNull("the mark is used once", memory.replacing)
        UpdatedNotice.replaced(context, "0.3.0-beta.44")
        assertEquals(1, notifications.size)
    }

    @Test
    fun android_tells_the_new_version_it_was_replaced() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val name = context.packageManager.getPackageInfo(context.packageName, 0).versionName!!
        memory.replacing = v(name)
        context.sendBroadcast(Intent(Intent.ACTION_MY_PACKAGE_REPLACED).setPackage(context.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("one notification", 1, notifications.size)
        assertEquals(UpdatedNotice.TITLE, notifications.single().extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun no_notification_when_they_are_not_allowed_nor_updated_otherwise() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        memory.replacing = v("0.3.0-beta.44")
        UpdatedNotice.replaced(context, "0.3.0-beta.44")
        assertTrue("not allowed", notifications.isEmpty())
        assertNull(memory.replacing)

        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        UpdatedNotice.replaced(context, "0.3.0-beta.44")
        assertTrue("not by its card", notifications.isEmpty())
        memory.replacing = v("0.3.0-beta.44")
        UpdatedNotice.replaced(context, "0.3.0-beta.45")
        assertTrue("another version than the card's", notifications.isEmpty())
        assertNull(memory.replacing)
    }

    private val notifications get() = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications

    /** A model that offers beta 44, its APK whole, Bobine's and newer, and allowed to install. */
    private fun offering(): UpdateModel {
        if (github.listing == null) github.listing = listing(release("v0.3.0-beta.44"))
        return model().apply {
            check()
            assertEquals(v("0.3.0-beta.44"), offered(this))
        }
    }

    private fun UpdateModel.release(): Release = state.release ?: error("no release on $state")

    /** GitHub's releases and the asset's download, as invented here. */
    private class FakeGitHub : Web {
        /** The list of releases; none: GitHub answers 500. */
        var listing: String? = null
        var apk: () -> InputStream = { ByteArrayInputStream(APK) }

        /** Where the release's download sends the APK. */
        var redirect: String = ASSET_URL

        /** The asset is gone: GitHub answers 404 for it. */
        var assetGone = false
        val asked = mutableListOf<String>()
        val agents = mutableSetOf<String>()
        val listings get() = asked.count { it == RELEASES_URL }

        override fun get(url: URL, userAgent: String, accept: String): Reply {
            asked += url.toString()
            agents += userAgent
            return when (url.toString()) {
                RELEASES_URL -> listing?.let { Reply(200, null, ByteArrayInputStream(it.toByteArray())) } ?: Reply(500, null, empty())
                DOWNLOAD_URL -> Reply(302, redirect, empty())
                DOWNLOAD_45_URL -> Reply(302, ASSET_45_URL, empty())
                ASSET_45_URL -> Reply(200, null, apk())
                ASSET_URL -> if (assetGone) Reply(404, null, empty()) else Reply(200, null, apk())
                else -> Reply(404, null, empty())
            }
        }

        private fun empty() = ByteArrayInputStream(ByteArray(0))
    }

    /** Android's installer: each APK a session, numbered. */
    private class FakeInstaller : Installer {
        val installs = mutableListOf<ByteArray>()
        val abandoned = mutableListOf<Int>()
        var abandonedAll = 0
        var session = 0

        /** Android 12 and later: the session asks for no window. */
        override var quiet = false

        /** The session cannot be written: nothing is handed to Android. */
        var fails = false

        /** What happens while the installer has the APK, before it gives the session's number. */
        var during: (Int) -> Unit = {}

        override fun install(apk: File): Int {
            if (fails) throw IOException("the session could not be written")
            installs += apk.readBytes()
            val id = 40 + installs.size
            during(id)
            session = id
            return id
        }

        override fun abandon(id: Int) {
            abandoned += id
        }

        override fun abandonAll() {
            abandonedAll++
        }
    }

    /** What Android would read of the installed app and of the APK. */
    private class FakePackages : Packages {
        var archived: Identity? = bobine(CODE_44)
        var allowed = true

        override fun installed() = INSTALLED

        override fun archive(apk: File) = archived

        override fun canInstall() = allowed
    }

    /** [bytes], cut [at] that byte: the network went. */
    private class Cutting(private val bytes: ByteArray, private val at: Int) : InputStream() {
        private var read = 0

        override fun read(): Int {
            if (read == at) throw IOException("connection reset")
            return if (read < bytes.size) bytes[read++].toInt() and 0xff else -1
        }
    }

    companion object {
        const val BETA_43 = "0.3.0-beta.43"
        const val AGENT = "Bobine/$BETA_43"
        const val T0 = 1_800_000_000_000L
        const val CODE_43 = 3003043L
        const val CODE_44 = 3003044L
        const val OUR_KEY = "0f3a"
        const val OTHER_KEY = "9c1d"
        val APK = ByteArray(300_000) { (it % 251).toByte() }
        val INSTALLED = bobine(CODE_43)
        const val RELEASES_URL = GitHub.RELEASES
        const val DOWNLOAD_URL = "https://github.com/KristenJestin/bobine/releases/download/v0.3.0-beta.44/bobine-0.3.0-beta.44.apk"
        const val ASSET_URL = "https://release-assets.githubusercontent.com/apk/44"
        const val DOWNLOAD_45_URL = "https://github.com/KristenJestin/bobine/releases/download/v0.3.0-beta.45/bobine-0.3.0-beta.45.apk"
        const val ASSET_45_URL = "https://release-assets.githubusercontent.com/apk/45"

        fun bobine(code: Long, signers: Set<String> = setOf(OUR_KEY)) = Identity(BOBINE, code, signers)

        fun listing(vararg releases: String) = releases.joinToString(",", "[", "]")

        /** A release as GitHub lists it, with its APK (or a Linux archive only), invented. */
        fun release(
            tag: String,
            apk: Boolean = true,
            draft: Boolean = false,
            url: String? = null,
        ): String {
            val version = tag.removePrefix("v")
            val name = if (apk) "bobine-$version.apk" else "bobine-$version-x86_64-linux.tar.gz"
            val address = url ?: "https://github.com/KristenJestin/bobine/releases/download/$tag/$name"
            return """{"tag_name":"$tag","draft":$draft,"prerelease":${'-' in version},""" +
                """"assets":[{"name":"$name","size":${APK.size},"browser_download_url":"$address"}]}"""
        }
    }
}
