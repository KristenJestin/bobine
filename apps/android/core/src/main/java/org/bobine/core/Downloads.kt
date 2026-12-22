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
     * Does the queued downloads, one at a time, until none is left: what the download worker runs.
     * [RunEnd.WAITING]: the server could not be reached, what it cut is queued again.
     */
    fun run(): RunEnd

    fun pause(id: String)

    fun resume(id: String)

    /** Stops a download if it runs and deletes its files. */
    fun remove(id: String)

    /** Keeps a play made with no server: where the viewer stopped, or watched when [ended]. */
    fun recordPlay(id: String, positionMs: Long, ended: Boolean)

    /**
     * Tells the server the plays made offline, then checks each download against it: what the sync
     * worker runs. False when the server cannot be reached.
     */
    fun sync(): Boolean

    /** Whether the server answers: the app opens on the downloads when it does not. */
    fun serverAnswers(): Boolean
}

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

enum class RunEnd { FINISHED, WAITING }
