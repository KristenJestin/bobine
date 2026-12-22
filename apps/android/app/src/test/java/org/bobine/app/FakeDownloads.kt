package org.bobine.app

import org.bobine.core.CoreException
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage
import org.bobine.core.RunEnd

/** Invented titles: no real server, user or library. */
fun row(
    id: String,
    title: String,
    state: DownloadState = DownloadState.Done,
    series: String? = null,
    season: Int? = null,
    episode: Int? = null,
    received: Long = 1_000_000_000,
    size: Long? = 1_000_000_000,
) = DownloadRow(
    id = id,
    title = title,
    caption = null,
    series = series,
    seriesTitle = series?.let { "Tide Tales" },
    season = season,
    episode = episode,
    state = state,
    received = received,
    size = size,
    poster = null,
    watched = false,
    gone = false,
    update = false,
)

/**
 * The downloads as the screens and the workers see them, in memory: what each call was, and the
 * answers a test sets.
 */
class FakeDownloads : Downloads {
    val rows = mutableListOf<DownloadRow>()
    val calls = mutableListOf<String>()
    var free = 50_000_000_000L
    /** What a new download needs: refused beyond [free]. */
    var needed = 0L
    var answers = true
    var runEnd = RunEnd.FINISHED
    var synced = true
    val plays = mutableListOf<Triple<String, Long, Boolean>>()

    override fun page() = DownloadsPage(rows.toList(), rows.sumOf { it.received }, free).also { calls += "page" }

    override fun status(id: String) = rows.firstOrNull { it.id == id }

    override fun downloadFilm(id: String, version: String?) = queue(id, "film")

    override fun downloadEpisode(id: String, version: String?) = queue(id, "episode")

    private fun queue(id: String, kind: String) {
        calls += "download $kind $id"
        if (needed > free) {
            throw CoreException(String.format(java.util.Locale.ROOT, "Not enough space: %.1f GB needed, %.1f GB free.", needed / 1e9, free / 1e9))
        }
        rows += row(id, "The Quiet Harbour", DownloadState.Queued, received = 0)
    }

    override fun downloadSeason(series: String, season: String) = 0.also { calls += "season $season" }

    override fun run() = runEnd.also { calls += "run" }

    override fun pause(id: String) {
        calls += "pause $id"
        set(id, DownloadState.Paused("Paused"))
    }

    override fun resume(id: String) {
        calls += "resume $id"
        set(id, DownloadState.Queued)
    }

    override fun remove(id: String) {
        calls += "remove $id"
        rows.removeAll { it.id == id }
    }

    override fun recordPlay(id: String, positionMs: Long, ended: Boolean) {
        plays += Triple(id, positionMs, ended)
    }

    override fun sync() = synced.also { calls += "sync" }

    override fun serverAnswers() = answers.also { calls += "serverAnswers" }

    fun set(id: String, state: DownloadState, received: Long? = null) {
        val at = rows.indexOfFirst { it.id == id }
        rows[at] = rows[at].copy(state = state, received = received ?: rows[at].received)
    }
}
