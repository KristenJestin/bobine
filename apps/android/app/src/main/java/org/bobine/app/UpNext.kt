package org.bobine.app

import org.bobine.core.NextEpisode

/** How long the next episode waits before it plays by itself, as on the desktop (`COUNTDOWN`). */
const val UP_NEXT_MS = 10_000L

/**
 * The next episode offered at the end of a film (#241): counted down and played by itself when the
 * settings say so, else waiting for a tap. [now] is the clock, in milliseconds.
 */
class UpNext(private val now: () -> Long) {
    var episode: NextEpisode? = null
        private set

    fun offer(next: NextEpisode, byItself: Boolean) {
        episode = next
    }

    fun secondsLeft(): Int? = null

    fun cancel() {}

    fun take(asked: Boolean = false): NextEpisode? = null
}
