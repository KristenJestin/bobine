package org.bobine.app

import org.bobine.core.CoreException
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer

/**
 * Plays a title from its download, even online, when it is downloaded whole, in the version asked
 * (or none was); else from [server]. [offline] says the server cannot be reached: a download's play
 * then asks nothing of it, its reports going to the journal.
 */
class LocalFirst(
    private val server: ServerPlayer?,
    private val downloads: Downloads,
    private val offline: () -> Boolean,
) : ServerPlayer {
    override fun play(item: String, version: String?): ServerPlayback {
        val kept = runCatching { downloads.status(item) }.getOrNull()
        if (kept != null && kept.state == DownloadState.Done && (version == null || version == kept.version)) {
            return downloads.play(item, offline())
        }
        return server?.play(item, version) ?: throw CoreException("This title is not downloaded.")
    }

    override fun toString() = "LocalFirst"
}
