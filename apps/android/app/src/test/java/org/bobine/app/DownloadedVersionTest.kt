package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bobine.core.DownloadState
import org.bobine.core.EpisodeRow
import org.bobine.core.SealedTokens
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer
import org.bobine.core.Track
import org.bobine.core.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A title on the phone in another version than the server's first (#295): its page opens on the
 * version downloaded, and its Play plays the file, online too. Invented data, a fake core.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadedVersionTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))
    private val downloads = FakeDownloads()
    private val server = Server()

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    /** The server's player: what it was asked to play. */
    private class Server : ServerPlayer {
        val played = mutableListOf<String>()

        override fun play(item: String, version: String?, quality: Long?): ServerPlayback {
            played += "$item ${version ?: "-"}"
            return FakeServerPlayback()
        }

        override fun trailer(item: String): ServerPlayback = FakeServerPlayback()
    }

    /** The film `f1` (`4K HDR10` first, `1080p` second) on the phone in [version], as [state]. */
    private fun kept(version: String, state: DownloadState = DownloadState.Done, playable: Boolean = state == DownloadState.Done) {
        downloads.rows += row("f1", "The Quiet Harbour", state, playable = playable).copy(version = version, versionName = "1080p")
    }

    private fun film() = FilmModel(core, "f1", scope, io, downloads = downloads).apply { load() }

    /** What Play on [model]'s page asks: the film, in the version the page shows. */
    private fun playFrom(model: FilmModel) {
        val page = (model.state as Load.Ready).value
        LocalFirst(server, downloads) { false }.open(PlayRequest(page.id, page.versions[model.version].id))
    }

    private fun filePlays() = downloads.calls.filter { it.startsWith("play") }

    @Test
    fun a_films_page_opens_on_the_version_downloaded() {
        kept("v1080")
        val model = film()
        assertEquals("the page does not open on the version on the phone", 1, model.version)
        assertEquals("v1080", model.downloaded)
        playFrom(model)
        assertEquals("the server was asked for a film on the phone", emptyList<String>(), server.played)
        assertEquals(listOf("play f1 online"), filePlays())
    }

    @Test
    fun the_sheet_says_which_version_is_on_the_phone() {
        kept("v1080")
        val model = film()
        val versions = (model.state as Load.Ready).value.versions
        assertEquals(listOf(null, "On this phone"), versions.map { versionNote(it, model.downloaded) })
        // Another version chosen: that one plays, from the server.
        model.version = 0
        playFrom(model)
        assertEquals(listOf("f1 v4k"), server.played)
        assertTrue("the file played for another version", filePlays().isEmpty())
    }

    @Test
    fun an_episode_downloaded_plays_its_file_without_asking_the_version() = runBlocking {
        val versions = listOf(Version("v4k", "4K HDR10", listOf(Track("English", "AAC 5.1")), emptyList()), Version("v1080", "1080p", emptyList(), emptyList()))
        val bell = EpisodeRow("e2", "s2", 2, 2, "Bell Tower", null, null, 50, null, false, downloadable = true, versions = versions)
        val light = bell.copy(id = "e1", title = "First Light")
        downloads.rows += row("e2", "Bell Tower", series = "t1", season = 2, episode = 2).copy(version = "v1080")
        assertFalse("a downloaded episode asks its version", asksVersion(bell, downloads, io))
        LocalFirst(server, downloads) { false }.open(PlayRequest(bell.id))
        assertEquals(listOf("play e2 online"), filePlays())
        // Not downloaded: it asks, as before; one version asks nothing.
        assertTrue("an episode not downloaded does not ask its version", asksVersion(light, downloads, io))
        assertFalse(asksVersion(light.copy(versions = versions.take(1)), downloads, io))
        assertTrue("with no downloads the episode does not ask", asksVersion(light, null, io))
    }

    @Test
    fun a_download_not_finished_removed_or_without_its_file_changes_nothing() {
        kept("v1080", DownloadState.Downloading)
        assertEquals("a download on its way chose the version", 0, film().version)
        downloads.rows.clear()
        kept("v1080", playable = false)
        val missing = film()
        assertEquals("a download without its file chose the version", 0, missing.version)
        assertNull(missing.downloaded)
        downloads.rows.clear()
        assertEquals(0, film().version)
        // Its version gone from the server: the first.
        kept("v720")
        assertEquals(0, film().version)
    }

    @Test
    fun a_download_that_ends_while_the_page_shows_keeps_the_version_chosen() {
        kept("v1080", DownloadState.Downloading)
        val model = film()
        model.version = 0
        // The download ends; back from the player, the page is read again.
        downloads.set("f1", DownloadState.Done)
        downloads.rows[0] = downloads.rows[0].copy(playable = true)
        model.refresh()
        assertEquals("the version chosen changed", 0, model.version)
    }
}
