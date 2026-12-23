package org.bobine.app

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.CoreException
import org.bobine.core.DownloadRow
import org.bobine.core.Downloads
import org.bobine.core.EpisodeRow
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer

/**
 * Plays a title from its download, even online, when its file is whole on the phone, in the version asked
 * (or none was); else from [server]. [offline] says the server cannot be reached: a download's play
 * then asks nothing of it, its reports going to the journal.
 */
class LocalFirst(
    private val server: ServerPlayer?,
    private val downloads: Downloads,
    private val offline: () -> Boolean,
) : ServerPlayer {
    /** A download plays its file whatever the [quality]. */
    override fun play(item: String, version: String?, quality: Long?): ServerPlayback {
        val kept = runCatching { downloads.status(item) }.getOrNull()
        if (kept != null && kept.playable && (version == null || version == kept.version)) {
            return downloads.play(item, offline())
        }
        return server?.play(item, version, quality) ?: throw CoreException("This title is not downloaded.")
    }

    override fun playNext(item: String, version: String?, quality: Long?): ServerPlayback {
        val kept = runCatching { downloads.status(item) }.getOrNull()
        if (kept != null && kept.playable) return downloads.play(item, offline())
        return play(item, version, quality)
    }

    /** A trailer is never downloaded: the server's. */
    override fun trailer(item: String): ServerPlayback = server?.trailer(item) ?: throw CoreException("This trailer is on the server.")

    override fun toString() = "LocalFirst"
}

/** Whether Play on [episode] asks which version plays: in several versions, and none on the phone. */
internal suspend fun asksVersion(episode: EpisodeRow, downloads: Downloads?, io: CoroutineContext = Dispatchers.IO): Boolean =
    episode.versions.size > 1 && downloads?.onPhone(episode.id, io) == null

/** The download of [id] whose file is whole on the phone: what [LocalFirst] plays. Read on [io]: it is local, never on the main thread. */
internal suspend fun Downloads.onPhone(id: String, io: CoroutineContext): DownloadRow? =
    runCatching { withContext(io) { status(id) } }.getOrNull()?.takeIf { it.playable }
