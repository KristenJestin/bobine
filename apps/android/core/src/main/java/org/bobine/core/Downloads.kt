package org.bobine.core

/**
 * The phone's downloads (#149), in plain Kotlin: [RustDownloads] is the real one, over the core's
 * `Downloader` (the desktop's engine: the queue on disk, one download at a time, the free-space
 * check, resume, the offline journal and its sync); the screens' and workers' tests use a fake.
 * Every call blocks: they are made off the main thread. No record carries an address or the token.
 */
interface Downloads {
    /** Every download in the order of the queue, what they weigh and the space left. */
    fun page(): DownloadsPage

    /** The download of a film or an episode, if there is one. */
    fun status(id: String): DownloadRow?

    /**
     * Queues a film, [version] or its first one. Refused ([CoreException]) when the server does not
     * let it be downloaded, or when the phone lacks room for it and a margin: the message says how
     * much is missing.
     */
    fun downloadFilm(id: String, version: String?)

    fun downloadEpisode(id: String, version: String?)

    /** Queues each episode of a season that can be downloaded: how many. */
    fun downloadSeason(series: String, season: String): Int

    /**
     * Queues the next [count] episodes of a series not watched and not on the phone, across its
     * seasons, when the phone has room for them all: how many (#283).
     */
    fun downloadNext(series: String, count: Int): Int

    /**
     * Does the queued downloads, one at a time, until none is left or [stop] is: what the download
     * worker runs. [RunEnd.WAITING]: the network or a failing server cut a download, queued again
     * with its part. [RunEnd.STOPPED]: [stop] ended the transfer, the download stays queued and no
     * other starts. A session the server ended throws [CoreException.signedOut], the download
     * queued for the next sign-in.
     */
    fun run(stop: Stop): RunEnd

    fun pause(id: String)

    fun resume(id: String)

    /**
     * Downloads the server's new file of a download marked [DownloadRow.update], beside the kept one,
     * which plays on until the new one is whole: queued as a new download, when the phone has room.
     */
    fun startUpdate(id: String)

    /** Stops a download if it runs and deletes its files. */
    fun remove(id: String)

    /** Keeps a play made with no server: where the viewer stopped, or watched when [ended]. */
    fun recordPlay(id: String, positionMs: Long, ended: Boolean)

    /**
     * Tells the server the plays made offline, then checks each download against it: what the sync
     * worker runs. False while a play is left to tell (no server, or it refused it for now).
     */
    fun sync(): Boolean

    /** Whether the server answers: the app opens on the downloads when it does not. */
    fun serverAnswers(): Boolean

    /**
     * Plays the finished download [id] from its file: no conversion is ever asked for it. [offline]:
     * nothing is asked of the server, the play goes to the journal for the sync to tell it; online,
     * the server opens a session for it and is told of the play as of any.
     */
    fun play(id: String, offline: Boolean): ServerPlayback

    /** The page of the download [id], from what was kept with it: asks nothing of the server. */
    fun title(id: String): DownloadedTitle?

    /**
     * When each watched download goes by itself, [days] after its last play (#299): its id to the
     * days left, 0 when it goes at the next run. Reads only.
     */
    fun leaving(days: Int): Map<String, Int> = emptyMap()

    /** Removes the watched downloads not played for [days] (#299): how many went. Asks nothing of the server. */
    fun removeWatched(days: Int): Int = 0
}

/**
 * A downloaded title's page, from its download. [caption] is `2024 · 1h 50m`, or `Tidewater · S2 · E1`
 * for an episode; [poster] and [backdrop] are files of the download.
 */
data class DownloadedTitle(
    val id: String,
    val title: String,
    val caption: String,
    val overview: String?,
    val poster: String?,
    val backdrop: String?,
    val watched: Boolean,
    /** A film's logo kept with it, shown in place of its title (#373); an episode's page names the episode. */
    val logo: String? = null,
)

/** Where a download is. */
sealed interface DownloadState {
    data object Queued : DownloadState

    data object Downloading : DownloadState

    /** Paused by the viewer, by a full disk or for lack of room: [why] says which. */
    data class Paused(val why: String) : DownloadState

    data object Done : DownloadState

    data class Failed(val why: String) : DownloadState
}

/**
 * One download. [caption] is a film's year or an episode's `S1 · E2`; [series], [seriesTitle],
 * [season] and [episode] group an episode on the page. [poster] is a file of the download.
 */
data class DownloadRow(
    val id: String,
    val title: String,
    val caption: String?,
    val series: String?,
    val seriesTitle: String?,
    val season: Int?,
    val episode: Int?,
    val state: DownloadState,
    val received: Long,
    val size: Long?,
    val poster: String?,
    val watched: Boolean,
    val gone: Boolean,
    val update: Boolean,
    /** The version downloaded. */
    val version: String? = null,
    /** The version downloaded as the pages name it: `4K HDR10`, `1080p`. */
    val versionName: String? = null,
    /**
     * Its file is whole on the phone and plays: also when what comes after it (subtitles, thumbnails,
     * images) failed or was cut, and while an update comes.
     */
    val playable: Boolean = false,
) {
    /** How much of the file is on the phone, from 0 to 1; 0 while its size is unknown. */
    val progress: Float
        get() = when {
            state == DownloadState.Done -> 1f
            size == null || size <= 0 -> 0f
            else -> (received.toFloat() / size).coerceIn(0f, 1f)
        }
}

data class DownloadsPage(val rows: List<DownloadRow>, val used: Long, val free: Long)

enum class RunEnd { FINISHED, WAITING, STOPPED }

/**
 * What stops one run of the queue ([Downloads.run]): the download worker stops it when the system
 * stops the work (the Wi-Fi is gone, a time limit, a sign-out), so the transfer ends there and not
 * later over mobile data.
 */
class Stop {
    private var stopped = false
    private val then = mutableListOf<() -> Unit>()

    /** Stops the run, now or as soon as it starts. */
    fun stop() {
        val actions = synchronized(this) {
            if (stopped) return
            stopped = true
            then.toList()
        }
        actions.forEach { it() }
    }

    /** Runs [action] once the run is stopped: at once when it already is. */
    fun whenStopped(action: () -> Unit) {
        val now = synchronized(this) {
            if (!stopped) then += action
            stopped
        }
        if (now) action()
    }
}
