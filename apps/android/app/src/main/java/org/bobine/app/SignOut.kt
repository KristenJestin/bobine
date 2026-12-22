package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.Downloads

/**
 * The sign-out, asked from the Home's menu: with downloads on the phone, it first says they stay
 * (hidden until the same account signs in again) and offers to remove them with it.
 * [signOut] signs out, the downloads removed first when it is told to.
 */
class SignOutModel(
    private val downloads: Downloads?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val signOut: (remove: Boolean) -> Unit,
) {
    /** What the question says of the downloads; none while it is not asked. */
    var staying by mutableStateOf<String?>(null)
        private set

    fun ask() = signOut(false)

    fun cancel() {
        staying = null
    }

    fun keep() {
        staying = null
        signOut(false)
    }

    fun removeThem() {
        staying = null
        signOut(true)
    }
}

/** Removes every download of the account signed in: before its sign-out, while its session holds. */
suspend fun removeAll(downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO) = withContext(io) {
    val rows = runCatching { downloads.page().rows }.getOrDefault(emptyList())
    rows.forEach { runCatching { downloads.remove(it.id) } }
}
