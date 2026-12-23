package org.bobine.app

import org.bobine.core.CoreException
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadState
import org.bobine.core.DownloadedTitle
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage
import org.bobine.core.RunEnd
import org.bobine.core.ServerPlayback
import org.bobine.core.Stop
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
    playable: Boolean = state == DownloadState.Done,
    versionName: String? = null,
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
    version = "s1",
    versionName = versionName,
    playable = playable,
)

/**
 * The downloads as the screens and the workers see them, in memory: what each call was, and the
 * answers a test sets.
 */
class FakeDownloads : Downloads {
    val rows = mutableListOf<DownloadRow>()
    /** Read by the test while a worker writes to it. */
    val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    var free = 50_000_000_000L
    /** What a new download needs: refused beyond [free]. */
    var needed = 0L
    var answers = true
    /** The server's answer waits for it, as a server that does not answer for a while. */
    var answering: CountDownLatch? = null
    var runEnd = RunEnd.FINISHED
    var synced = true
    /** A run goes on until it is stopped, as a long transfer: at most 5 s here. */
    var blocking = false
    val plays = mutableListOf<Triple<String, Long, Boolean>>()
    /** Why a removal is refused, as a disk that does not let the files go. */
    var removeRefused: String? = null

    override fun page() = synchronized(rows) { DownloadsPage(rows.toList(), rows.sumOf { it.received }, free) }.also { calls += "page" }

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

    override fun downloadNext(series: String, count: Int) = 0.also { calls += "next $series $count" }

    override fun run(stop: Stop): RunEnd {
        calls += "run"
        if (!blocking) return runEnd
        val stopped = CountDownLatch(1)
        stop.whenStopped { stopped.countDown() }
        if (!stopped.await(5, TimeUnit.SECONDS)) return runEnd
        calls += "stopped"
        return RunEnd.STOPPED
    }

    override fun pause(id: String) {
        calls += "pause $id"
        set(id, DownloadState.Paused("Paused"))
    }

    override fun resume(id: String) {
        calls += "resume $id"
        set(id, DownloadState.Queued)
    }

    override fun startUpdate(id: String) {
        calls += "update $id"
        val at = rows.indexOfFirst { it.id == id }
        rows[at] = rows[at].copy(state = DownloadState.Queued, received = 0)
    }

    override fun remove(id: String) {
        calls += "remove $id"
        removeRefused?.let { throw CoreException(it) }
        rows.removeAll { it.id == id }
    }

    override fun recordPlay(id: String, positionMs: Long, ended: Boolean) {
        plays += Triple(id, positionMs, ended)
    }

    /** What the server's answer changes, as a test says: run by [sync]. */
    var onSync: () -> Unit = {}

    override fun sync() = synced.also {
        onSync()
        calls += "sync"
    }

    override fun serverAnswers(): Boolean {
        answering?.await(10, TimeUnit.SECONDS)
        calls += "serverAnswers"
        return answers
    }

    override fun play(id: String, offline: Boolean): ServerPlayback {
        calls += "play $id ${if (offline) "offline" else "online"}"
        return FakeServerPlayback()
    }

    override fun title(id: String): DownloadedTitle? {
        calls += "title $id"
        return rows.firstOrNull { it.id == id }?.let {
            DownloadedTitle(it.id, it.title, "1998 · 1h 50m", "A lighthouse keeper finds a boat with no crew.", null, null, it.watched)
        }
    }

    /** Each watched download's days left before it goes by itself (#299), as a test sets them. */
    val going = mutableMapOf<String, Int>()

    override fun leaving(days: Int): Map<String, Int> = going.toMap().also { calls += "leaving $days" }

    /** Called by WorkManager's workers too: the rows change under their lock, then the call is said. */
    override fun removeWatched(days: Int): Int {
        val removed = synchronized(rows) {
            val due = going.filterValues { it == 0 }.keys.toList()
            rows.removeAll { it.id in due }
            due.forEach { going.remove(it) }
            due.size
        }
        calls += "removeWatched $days"
        return removed
    }

    fun set(id: String, state: DownloadState, received: Long? = null) {
        val at = rows.indexOfFirst { it.id == id }
        rows[at] = rows[at].copy(state = state, received = received ?: rows[at].received)
    }
}
