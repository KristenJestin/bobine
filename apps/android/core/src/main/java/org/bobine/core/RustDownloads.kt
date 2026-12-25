package org.bobine.core

import java.io.File
import org.bobine.core.ffi.Downloader
import org.bobine.core.ffi.MobileException
import org.bobine.core.ffi.RunStop
import org.bobine.core.ffi.DownloadRow as FfiRow
import org.bobine.core.ffi.DownloadState as FfiState
import org.bobine.core.ffi.RunEnd as FfiRunEnd

/**
 * The downloads of the account signed in, under [folder]: the app's `getExternalFilesDir`, data the
 * system never clears. One per process: [coreOf] is the core the app holds now (a new one at each
 * start of the activity, one made afresh after a refusal), which the one engine follows; none, no
 * one can be signed in yet.
 */
class RustDownloads(private val coreOf: () -> RustCore?, private val folder: File) : Downloads {
    private var made: Downloader? = null
    private var attached: RustCore? = null

    @Synchronized
    private fun downloader(): Downloader {
        val core = coreOf() ?: throw CoreException("No one is signed in. Sign in to go on.", signedOut = true)
        val downloader = made ?: Downloader(core.ffi, folder.path).also {
            made = it
            attached = core
        }
        if (attached !== core) {
            downloader.attach(core.ffi)
            attached = core
        }
        return downloader
    }

    override fun page() = refused {
        downloader().page().let { page -> DownloadsPage(page.rows.map { it.row() }, page.used.toLong(), page.free.toLong()) }
    }

    override fun status(id: String) = refused { downloader().status(id)?.row() }

    override fun downloadFilm(id: String, version: String?) = refused { downloader().downloadFilm(id, version) }

    override fun downloadEpisode(id: String, version: String?) = refused { downloader().downloadEpisode(id, version) }

    override fun downloadSeason(series: String, season: String) = refused { downloader().downloadSeason(series, season).toInt() }

    override fun downloadNext(series: String, count: Int) = refused { downloader().downloadNext(series, count.toUInt()).toInt() }

    override fun run(stop: Stop) = refused {
        val halt = RunStop()
        stop.whenStopped { halt.stop() }
        when (downloader().run(halt)) {
            FfiRunEnd.FINISHED -> RunEnd.FINISHED
            FfiRunEnd.WAITING -> RunEnd.WAITING
            FfiRunEnd.STOPPED -> RunEnd.STOPPED
        }
    }

    override fun pause(id: String) = refused { downloader().pause(id) }

    override fun resume(id: String) = refused { downloader().resume(id) }

    override fun startUpdate(id: String) = refused { downloader().startUpdate(id) }

    override fun remove(id: String) = refused { downloader().remove(id) }

    override fun recordPlay(id: String, positionMs: Long, ended: Boolean) =
        refused { downloader().recordPlay(id, positionMs.coerceAtLeast(0).toULong(), ended) }

    override fun sync() = refused { downloader().sync() }

    override fun serverAnswers() = runCatching { downloader() }.getOrNull()?.serverAnswers() ?: false

    override fun play(id: String, offline: Boolean): ServerPlayback = refused { RustPlayer.RustPlayback(downloader().play(id, offline)) }

    override fun leaving(days: Int) = refused {
        downloader().leaving(days.coerceAtLeast(0).toUInt()).associate { it.id to it.days.toInt() }
    }

    override fun removeWatched(days: Int) = refused { downloader().removeWatched(days.coerceAtLeast(0).toUInt()).toInt() }

    override fun title(id: String) = refused {
        downloader().title(id)?.let { DownloadedTitle(it.id, it.title, it.caption, it.overview, it.poster, it.backdrop, it.watched, it.logo) }
    }

    override fun toString() = "RustDownloads"

    private fun FfiRow.row() = DownloadRow(
        id = id,
        title = title,
        caption = caption,
        series = series,
        seriesTitle = seriesTitle,
        season = season?.toInt(),
        episode = episode?.toInt(),
        state = when (val now = state) {
            is FfiState.Queued -> DownloadState.Queued
            is FfiState.Downloading -> DownloadState.Downloading
            is FfiState.Paused -> DownloadState.Paused(now.why)
            is FfiState.Done -> DownloadState.Done
            is FfiState.Failed -> DownloadState.Failed(now.why)
        },
        received = received.toLong(),
        size = size?.toLong(),
        poster = poster,
        watched = watched,
        gone = gone,
        update = update,
        version = version,
        versionName = versionName,
        playable = playable,
    )

    private fun <T> refused(call: () -> T): T = try {
        call()
    } catch (error: MobileException.SignedOut) {
        throw CoreException(error.why, signedOut = true)
    } catch (error: MobileException.Refused) {
        throw CoreException(error.why)
    }
}
