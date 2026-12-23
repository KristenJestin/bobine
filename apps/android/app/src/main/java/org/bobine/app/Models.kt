package org.bobine.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.bobine.core.CoreException

/** What a screen asked of the core: on its way, there, or why not. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>

    data class Ready<T>(val value: T) : Load<T>

    /** [signedOut]: the server no longer accepts the token, the app goes back to the sign-in. */
    data class Failed(val why: String, val signedOut: Boolean = false) : Load<Nothing>
}

/**
 * Runs [call] off the main thread; what it threw becomes a [Load.Failed] said for the user. A
 * cancelled call is not a failure: it goes on up, and nothing is shown for it.
 */
suspend fun <T> loaded(io: CoroutineContext, call: () -> T): Load<T> = try {
    Load.Ready(withContext(io) { call() })
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: CoreException) {
    Load.Failed(failure.message ?: "The server could not be asked.", failure.signedOut)
} catch (failure: Exception) {
    Load.Failed("The server could not be asked.")
}

/** The facts under a title: `1998 · 1h 50m · PG-13`. */
fun facts(year: Int?, minutes: Int?, ageRating: String?): String = listOfNotNull(
    year?.toString(),
    minutes?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
    ageRating,
).joinToString(" · ")

/**
 * The pages of one place of the browser, the one shown last: what is opened goes on top, Back
 * takes it off. [first] is the place's own page, and [rest] what was opened over it.
 */
class BackStack<T>(first: T, rest: List<T> = emptyList()) {
    var entries by mutableStateOf(listOf(first) + rest)
        private set

    fun push(entry: T) {
        entries = entries + entry
    }

    /**
     * Takes the top page off, never the first: a page sliding away still takes a tap, so two
     * quick Backs come here twice. [from], the page whose Back it is, when it is no longer on
     * top, goes back no further.
     */
    fun back(from: T? = null) {
        if (entries.size <= 1 || (from != null && entries.last() !== from)) return
        entries = entries.dropLast(1)
    }

    /** Back to the first page at once: a second tap on its place in the bar (#238). */
    fun toFirst() {
        if (entries.size > 1) entries = entries.take(1)
    }
}
