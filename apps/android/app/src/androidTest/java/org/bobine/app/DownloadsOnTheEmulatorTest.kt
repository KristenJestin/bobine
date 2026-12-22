package org.bobine.app

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread
import org.bobine.core.DownloadState
import org.bobine.core.Stop
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real app and the real Rust core download a film from a fake Jellyfin server inside the test:
 * Download on the film's page, the file whole in the app's own storage, the Downloads page listing
 * it, and nothing the core keeps naming the server or carrying the token.
 */
class DownloadsOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun waitFor(tag: String, text: String? = null) = rule.waitUntil(30_000) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
        rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    /**
     * The next test starts signed out, with no download left and no download worker or notification
     * running: as a phone just installed.
     */
    @After
    fun signOut() {
        val core = rule.activity.core
        WorkManager.getInstance(context).cancelUniqueWork(Downloading.WORK).result.get()
        thread {
            runCatching { Phone.downloads(context).remove(FILM) }
            runCatching { core.signOut() }
        }.join()
    }

    @Test
    fun a_film_downloads_from_its_page_and_shows_on_the_downloads_page() {
        // The Download button asks to show its notification first: granted here, no dialog.
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        FakeServer(ROUTES).use { server ->
            waitFor("address")
            rule.onNodeWithTag("address").performTextClearance()
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            waitFor("home")

            rule.onAllNodes(hasText(TITLE)).onFirst().performClick()
            waitFor("download", "Download")
            screenshot("film")
            rule.onNodeWithTag("download").performClick()

            // The worker waits for Wi-Fi, which the emulator may not say it has: the queue is run
            // here too, which waits for the worker's run when it has one.
            val downloads = Phone.downloads(context)
            val until = SystemClock.uptimeMillis() + 60_000
            while (downloads.status(FILM)?.state != DownloadState.Done) {
                assertTrue("the film did not download: ${downloads.status(FILM)}", SystemClock.uptimeMillis() < until)
                downloads.run(Stop())
                SystemClock.sleep(200)
            }
            assertEquals(MEDIA.length.toLong(), downloads.status(FILM)!!.received)
            waitFor("download", "Downloaded")
            screenshot("film-downloaded")

            rule.onNodeWithTag("back").performClick()
            waitFor("home")
            rule.onNodeWithTag("menu").performClick()
            rule.onNodeWithTag("downloads-page").performClick()
            waitFor("download:$FILM")
            waitFor("space", "used")
            screenshot("downloads")
            // The system's Back goes back to the Home, not out of the app.
            rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
            waitFor("home")

            val root = File(context.getExternalFilesDir(null), "downloads")
            val media = root.walkTopDown().single { it.name == "media.mkv" }
            assertEquals(MEDIA, media.readText())
            assertTrue("the poster was not kept", root.walkTopDown().any { it.parentFile?.name == "images" })
            val kept = root.walkTopDown().filter { it.isFile && it.extension == "json" }.joinToString("\n") { it.readText() }
            assertFalse("a manifest names the server", kept.contains(server.address))
            assertFalse("a manifest carries the token", kept.contains(TOKEN))
            assertTrue("the file was not asked", server.requests.any { it.startsWith("GET /Items/$SOURCE/Download") })
            assertFalse("a request carried the token in its address", server.requests.any { it.contains(TOKEN) })
        }
    }

    private companion object {
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILMS = "11111111111111111111111111111111"
        const val FILM = "f0000000000000000000000000000001"
        const val SOURCE = "5a000000000000000000000000000001"
        const val TITLE = "The Invented Harbour"
        /** The film's whole file: invented bytes. */
        const val MEDIA = "the invented harbour, every byte of it, from the first to the last"

        /** A plain poster: enough for the screenshot to show where it is. */
        fun png(): ByteArray {
            val bitmap = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.rgb(70, 92, 110))
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }

        val CARD = """{"Id":"$FILM","Name":"$TITLE","Type":"Movie","ProductionYear":2024,"RunTimeTicks":600000000,"ImageTags":{"Primary":"p-$FILM"}}"""

        /** What Jellyfin answers, invented. */
        val ROUTES: Map<String, Any> = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[{"Name":"Films","Id":"$FILMS","CollectionType":"movies","Type":"CollectionFolder"}],"TotalRecordCount":1}""",
            "/Sessions/Logout" to "",
            "/UserItems/Resume" to """{"Items":[],"TotalRecordCount":0}""",
            "/Shows/NextUp" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/Latest" to "[$CARD]",
            "/Items/$FILM" to """{"Name":"$TITLE","Id":"$FILM","Type":"Movie","ProductionYear":2024,"RunTimeTicks":600000000,"CanDownload":true,"ImageTags":{"Primary":"p-$FILM"},"UserData":{"Played":false,"PlaybackPositionTicks":0},"MediaSources":[{"Id":"$SOURCE","Name":"$TITLE","Container":"mkv","Size":${MEDIA.length},"ETag":"invented-1","MediaStreams":[]}]}""",
            "/Items/$FILM/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$FILM/Images/Primary" to png(),
            "/Items/$SOURCE/Download" to MEDIA,
            "/MediaSegments/$FILM" to """{"Items":[]}""",
        )
    }
}
