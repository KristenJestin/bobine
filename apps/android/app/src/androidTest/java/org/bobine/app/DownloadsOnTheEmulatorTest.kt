package org.bobine.app

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.bobine.core.DownloadState
import org.bobine.core.RunEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real app and the real Rust core download a film from a fake Jellyfin server inside the test:
 * the file lands in the app's own storage, whole, the Downloads page lists it, and nothing the core
 * keeps names the server or carries the token.
 */
class DownloadsOnTheEmulatorTest : EmulatorTest() {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun waitFor(tag: String, text: String? = null) = rule.waitUntil(30_000) {
        val matcher = if (text == null) hasTestTag(tag) else hasTestTag(tag) and hasText(text, substring = true)
        rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun a_film_downloads_from_the_server_and_shows_on_the_downloads_page() {
        FakeServer(ROUTES).use { server ->
            waitFor("address")
            rule.onNodeWithTag("address").performTextInput(server.address)
            rule.onNodeWithTag("user").performTextInput(USER)
            rule.onNodeWithTag("password").performTextInput(PASSWORD)
            rule.onNodeWithTag("password").performImeAction()
            waitFor("check", "The server knows you.")

            // What the Download button and the worker do, here at once: the worker waits for
            // Wi-Fi, which the emulator may not say it has.
            val downloads = Phone.downloads(context)
            downloads.downloadFilm(FILM, null)
            assertEquals(RunEnd.FINISHED, downloads.run())
            val row = downloads.status(FILM)!!
            assertEquals(DownloadState.Done, row.state)
            assertEquals(MEDIA.length.toLong(), row.received)

            rule.onNodeWithTag("downloads-page").performClick()
            waitFor("download:$FILM")
            waitFor("space", "used")
            screenshot("downloads")

            val root = File(context.getExternalFilesDir(null), "downloads")
            val media = root.walkTopDown().single { it.name == "media.mkv" }
            assertEquals(MEDIA, media.readText())
            val kept = root.walkTopDown().filter { it.isFile && it.extension == "json" }.joinToString("\n") { it.readText() }
            assertFalse("a manifest names the server", kept.contains(server.address))
            assertFalse("a manifest carries the token", kept.contains(TOKEN))
            assertTrue("the file was not asked", server.requests.any { it.startsWith("GET /Items/$SOURCE/Download") })
            assertFalse("a request carried the token in its address", server.requests.any { it.contains(TOKEN) })

            downloads.remove(FILM)
        }
    }

    private companion object {
        const val USER = "zoe"
        const val PASSWORD = "correct horse battery staple"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val FILM = "f0000000000000000000000000000001"
        const val SOURCE = "5a000000000000000000000000000001"
        /** The film's whole file: invented bytes. */
        const val MEDIA = "the invented harbour, every byte of it, from the first to the last"

        /** What Jellyfin answers, invented. */
        val ROUTES = mapOf(
            "/System/Info/Public" to """{"ServerName":"Invented Lighthouse","Version":"10.10.7","ProductName":"Jellyfin Server","Id":"a1b2c3d4e5f60718293a4b5c6d7e8f90"}""",
            "/Users/AuthenticateByName" to """{"User":{"Name":"$USER","Id":"0f1e2d3c4b5a69788796a5b4c3d2e1f0"},"AccessToken":"$TOKEN"}""",
            "/UserViews" to """{"Items":[{"Name":"Films","Id":"11111111111111111111111111111111","CollectionType":"movies","Type":"CollectionFolder"}],"TotalRecordCount":1}""",
            "/Items/$FILM" to """{"Name":"The Invented Harbour","Id":"$FILM","Type":"Movie","ProductionYear":2024,"RunTimeTicks":600000000,"CanDownload":true,"UserData":{"Played":false,"PlaybackPositionTicks":0},"MediaSources":[{"Id":"$SOURCE","Name":"The Invented Harbour","Container":"mkv","Size":${MEDIA.length},"ETag":"invented-1","MediaStreams":[]}]}""",
            "/Items/$FILM/Similar" to """{"Items":[],"TotalRecordCount":0}""",
            "/Items/$SOURCE/Download" to MEDIA,
            "/MediaSegments/$FILM" to """{"Items":[]}""",
            "/Sessions/Logout" to "",
        )
    }
}
