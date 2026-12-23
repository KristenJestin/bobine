package org.bobine.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.bobine.core.DownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A download removed from the title's page (#298): the sheet a press on Downloaded opens, on a
 * film's button, an episode's mark and a series' Download, against the fake downloads.
 */
class RemoveDownloadTest {
    private val downloads = FakeDownloads()

    /** Inline: each call finishes before the next line of the test. */
    private val inline = CoroutineScope(Dispatchers.Unconfined)
    private var started = 0

    private fun button(id: String, episode: Boolean = false) =
        DownloadButtonModel(downloads, Downloadable(id, episode), inline, Dispatchers.Unconfined) { started++ }.also { runBlocking { it.refresh() } }

    private fun choices(id: String) = downloadChoices(downloads.status(id)!!)

    @Test
    fun a_downloaded_film_is_removed_from_its_page() {
        downloads.rows += row("f1", "The Quiet Harbour", size = 1_400_000_000, received = 1_400_000_000, versionName = "1080p")
        val button = button("f1")
        assertEquals("Downloaded", button.label)
        button.tap()
        assertTrue("Downloaded opens no sheet", button.choosing)
        assertEquals("a press removed it at once", listOf("f1"), downloads.rows.map { it.id })
        assertEquals("the sheet does not say what is on the phone", listOf("1080p", "1.4 GB"), onPhone(downloads.status("f1")!!).toList())
        assertEquals(listOf("Remove from this phone" to DownloadChoice.REMOVE), choices("f1"))

        button.remove(playing = null)
        assertEquals(listOf("remove f1"), downloads.calls.filter { it.startsWith("remove") })
        assertFalse("the sheet stays open", button.choosing)
        assertEquals("the button does not say Download again at once", "Download", button.label)
        assertNull(button.refusal)
    }

    @Test
    fun an_episode_is_removed_from_its_mark() {
        downloads.rows += row("e1", "Low Water", series = "s1", season = 2, episode = 1)
        val mark = button("e1", episode = true)
        mark.tap()
        assertTrue("the mark opens no sheet", mark.choosing)
        assertEquals(listOf("Remove from this phone" to DownloadChoice.REMOVE), choices("e1"))
        mark.remove(playing = null)
        assertEquals(listOf("remove e1"), downloads.calls.filter { it.startsWith("remove") })
        assertEquals("Download", mark.label)
    }

    @Test
    fun a_download_under_way_is_stopped_from_there() {
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Downloading, received = 420_000_000)
        val button = button("f1")
        assertEquals("42%", button.label)
        button.tap()
        assertTrue("a download under way opens no sheet", button.choosing)
        assertEquals(listOf("Cancel the download" to DownloadChoice.CANCEL), choices("f1"))
        downloads.set("f1", DownloadState.Queued)
        assertEquals("a queued one is not cancelled as well", listOf("Cancel the download" to DownloadChoice.CANCEL), choices("f1"))
        button.remove(playing = null)
        assertEquals(listOf("remove f1"), downloads.calls.filter { it.startsWith("remove") })
        assertEquals("Download", button.label)
    }

    @Test
    fun a_paused_or_failed_download_goes_on_or_is_removed() {
        downloads.rows += row("f1", "The Quiet Harbour", DownloadState.Paused("Paused"), received = 300_000_000)
        downloads.rows += row("f2", "Amber Road", DownloadState.Failed("The server stopped answering."), received = 0)
        assertEquals(listOf("Resume" to DownloadChoice.GO_ON, "Remove from this phone" to DownloadChoice.REMOVE), choices("f1"))
        assertEquals(listOf("Try again" to DownloadChoice.GO_ON, "Remove from this phone" to DownloadChoice.REMOVE), choices("f2"))

        val paused = button("f1")
        paused.tap()
        assertTrue(paused.choosing)
        assertEquals("a press resumed it without asking", DownloadState.Paused("Paused"), downloads.status("f1")!!.state)
        paused.goOn()
        assertFalse(paused.choosing)
        assertEquals(DownloadState.Queued, downloads.status("f1")!!.state)
        assertEquals("the queue does not run", 1, started)

        val failed = button("f2")
        failed.tap()
        failed.remove(playing = null)
        assertNull(downloads.status("f2"))
        assertEquals("Download", failed.label)
    }

    @Test
    fun a_series_download_sheet_says_what_is_on_the_phone_and_removes_a_season() {
        downloads.rows += row("f1", "The Quiet Harbour")
        downloads.rows += row("e21", "Low Water", series = "s1", season = 2, episode = 1, size = 1_400_000_000, received = 1_400_000_000)
        downloads.rows += row("e22", "Bell Tower", series = "s1", season = 2, episode = 2, size = 1_400_000_000, received = 1_400_000_000)
        downloads.rows += row("e11", "First Light", series = "s1", season = 1, episode = 1, state = DownloadState.Downloading, received = 300_000_000)
        downloads.rows += row("o11", "The Long Table", series = "s2", season = 1, episode = 4)
        val sheet = SeriesDownloadsModel(downloads, "s1", inline, Dispatchers.Unconfined)
        runBlocking { sheet.refresh() }
        assertEquals(listOf("Season 1", "Season 2"), sheet.seasons.map { it.name })
        assertEquals(listOf("1 episode · 300 MB", "2 episodes · 2.8 GB"), sheet.seasons.map { it.said })

        val said = mutableListOf<String>()
        sheet.askRemove(sheet.seasons[1])
        assertEquals("removed before the confirmation", 5, downloads.rows.size)
        assertEquals("Remove 2 episodes of Season 2? They take 2.8 GB.", sheet.question)
        sheet.keep()
        assertNull(sheet.removing)
        assertEquals(5, downloads.rows.size)

        val changed = DownloadsChanged.count
        sheet.askRemove(sheet.seasons[1])
        sheet.confirmRemove(playing = null) { said += it }
        assertEquals(listOf("f1", "e11", "o11"), downloads.rows.map { it.id })
        assertEquals("the episodes' marks wait for their next turn", changed + 1, DownloadsChanged.count)
        assertEquals(listOf("2 episodes removed."), said)
        assertNull(sheet.removing)
        assertEquals("the sheet still says the season removed", listOf("Season 1"), sheet.seasons.map { it.name })

        sheet.askRemove(sheet.seasons[0])
        assertEquals("Remove 1 episode of Season 1? It takes 300 MB.", sheet.question)
    }

    @Test
    fun a_removal_that_fails_says_why() {
        downloads.rows += row("f1", "The Quiet Harbour")
        downloads.removeRefused = "The files could not be deleted: the storage is read-only."
        val button = button("f1")
        button.tap()
        button.remove(playing = null)
        assertEquals("The files could not be deleted: the storage is read-only.", button.refusal)
        assertEquals("the title is no longer Downloaded", "Downloaded", button.label)

        downloads.rows += row("e21", "Low Water", series = "s1", season = 2, episode = 1)
        val sheet = SeriesDownloadsModel(downloads, "s1", inline, Dispatchers.Unconfined)
        runBlocking { sheet.refresh() }
        val said = mutableListOf<String>()
        sheet.askRemove(sheet.seasons.single())
        sheet.confirmRemove(playing = null) { said += it }
        assertEquals(listOf("The files could not be deleted: the storage is read-only."), said)
        assertEquals(listOf("Season 2"), sheet.seasons.map { it.name })
    }

    @Test
    fun the_title_playing_is_not_removed_under_the_viewer() {
        downloads.rows += row("f1", "The Quiet Harbour")
        val button = button("f1")
        button.tap()
        button.remove(playing = "f1")
        assertTrue("the title playing was removed", downloads.calls.none { it.startsWith("remove") })
        assertEquals("This title is playing: close it to remove it.", button.refusal)
        assertEquals("Downloaded", button.label)

        downloads.rows += row("e21", "Low Water", series = "s1", season = 2, episode = 1)
        downloads.rows += row("e22", "Bell Tower", series = "s1", season = 2, episode = 2)
        val sheet = SeriesDownloadsModel(downloads, "s1", inline, Dispatchers.Unconfined)
        runBlocking { sheet.refresh() }
        val said = mutableListOf<String>()
        sheet.askRemove(sheet.seasons.single())
        sheet.confirmRemove(playing = "e22") { said += it }
        assertTrue("an episode of the season playing was removed", downloads.calls.none { it.startsWith("remove") })
        assertEquals(listOf("An episode of Season 2 is playing: close it to remove the season."), said)
    }
}
