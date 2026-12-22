package org.bobine.core

import java.io.File
import org.bobine.core.ffi.Downloader
import org.bobine.core.ffi.MobileException
import org.bobine.core.ffi.DownloadRow as FfiRow
import org.bobine.core.ffi.DownloadState as FfiState
import org.bobine.core.ffi.RunEnd as FfiRunEnd

/**
 * The downloads of the account signed in on [core], under [folder]: the app's
 * `getExternalFilesDir`, data the system never clears. One per app, as the core.
 */
class RustDownloads(core: RustCore, folder: File) : Downloads {
    private val downloader = Downloader(core.ffi, folder.path)

    override fun page() = refused {
        downloader.page().let { page -> DownloadsPage(page.rows.map { it.row() }, page.used.toLong(), page.free.toLong()) }
    }

    override fun status(id: String) = refused { downloader.status(id)?.row() }

    override fun downloadFilm(id: String, version: String?) = refused { downloader.downloadFilm(id, version) }

    override fun downloadEpisode(id: String, version: String?) = refused { downloader.downloadEpisode(id, version) }

    override fun downloadSeason(series: String, season: String) = refused { downloader.downloadSeason(series, season).toInt() }

    override fun run() = refused {
        when (downloader.run()) {
            FfiRunEnd.FINISHED -> RunEnd.FINISHED
            FfiRunEnd.WAITING -> RunEnd.WAITING
        }
    }

    override fun pause(id: String) = refused { downloader.pause(id) }

    override fun resume(id: String) = refused { downloader.resume(id) }

    override fun remove(id: String) = refused { downloader.remove(id) }

    override fun recordPlay(id: String, positionMs: Long, ended: Boolean) =
        refused { downloader.recordPlay(id, positionMs.coerceAtLeast(0).toULong(), ended) }

    override fun sync() = refused { downloader.sync() }

    override fun serverAnswers() = downloader.serverAnswers()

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
    )

    private fun <T> refused(call: () -> T): T = try {
        call()
    } catch (error: MobileException.SignedOut) {
        throw CoreException(error.why, signedOut = true)
    } catch (error: MobileException.Refused) {
        throw CoreException(error.why)
    }
}
