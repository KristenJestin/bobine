package org.bobine.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage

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

    /** Signs out at once with nothing downloaded; else says what stays first. */
    fun ask() {
        scope.launch {
            val page = downloads?.let { runCatching { withContext(io) { it.page() } }.getOrNull() }
            val said = page?.let(::stayingOf)
            if (said == null) signOut(false) else staying = said
        }
    }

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

/** What the sign-out says of the downloads on the phone: none when there are none. */
fun stayingOf(page: DownloadsPage): String? {
    val count = page.rows.size
    if (count == 0) return null
    val what = if (count == 1) "1 download stays" else "$count downloads stay"
    return "$what on this phone (${size(page.used)}): they are here again when you sign back in."
}

/** Removes every download of the account signed in: before its sign-out, while its session holds. */
suspend fun removeAll(downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO) = withContext(io) {
    val rows = runCatching { downloads.page().rows }.getOrDefault(emptyList())
    rows.forEach { runCatching { downloads.remove(it.id) } }
}

/** The sign-out's question, while it is asked: keep the downloads, remove them, or stay signed in. */
@Composable
fun SignOutQuestion(model: SignOutModel) {
    val said = model.staying ?: return
    AlertDialog(
        onDismissRequest = model::cancel,
        title = { Text("Sign out?") },
        text = { Text(said, modifier = Modifier.testTag("downloads-stay")) },
        // Stacked: three answers do not fit side by side on a narrow phone.
        confirmButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                TextButton(onClick = model::keep, modifier = Modifier.testTag("sign-out-keep")) { Text("Sign out", color = Cream) }
                TextButton(onClick = model::removeThem, modifier = Modifier.testTag("sign-out-remove")) {
                    Text("Sign out and remove them", color = Danger)
                }
                TextButton(onClick = model::cancel) { Text("Cancel", color = Muted) }
            }
        },
        containerColor = Raised,
        titleContentColor = Cream,
        textContentColor = Muted,
    )
}
