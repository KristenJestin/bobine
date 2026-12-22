package org.bobine.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.Downloads

/** Where a signed-in start opens: the home, or the downloads when the server cannot be reached. */
enum class Opening { HOME, DOWNLOADS }

/** How often the downloads opened offline ask whether the server answers again. */
const val RETRY_EVERY_MS = 30_000L

/**
 * Where the app opens once the session of the last start is found (no request for it): one call to
 * the server, and the downloads when it does not answer, so a phone in airplane mode opens on what
 * it can play instead of a spinner.
 */
suspend fun opening(downloads: Downloads?, io: CoroutineDispatcher = Dispatchers.IO): Opening {
    if (downloads == null) return Opening.HOME
    val answers = withContext(io) { runCatching { downloads.serverAnswers() }.getOrDefault(false) }
    return if (answers || true) Opening.HOME else Opening.DOWNLOADS
}
