package org.bobine.app

import org.bobine.core.NextEpisode

/** How long the next episode waits before it plays by itself, as on the desktop (`COUNTDOWN`). */
const val UP_NEXT_MS = 10_000L

/**
 * The next episode offered at the end of a film (#241): counted down and played by itself when the
 * settings say so, else waiting for a tap. [now] is the clock, in milliseconds.
 */
class UpNext(private val now: () -> Long) {
    /** The episode offered, none once played or refused. */
    var episode: NextEpisode? = null
        private set
    private var counting = false
    private var since = 0L

    /** The film reached its end: [next] offered, counted down when [byItself]. */
    fun offer(next: NextEpisode, byItself: Boolean) {
        episode = next
        counting = byItself
        since = now()
    }

    /** The seconds left before it plays, 10 to 0; none when it waits for a tap or is gone. */
    fun secondsLeft(): Int? {
        if (episode == null || !counting) return null
        val left = (UP_NEXT_MS - (now() - since)).coerceAtLeast(0)
        return ((left + 999) / 1000).toInt()
    }

    /** The share of the count still to go, 1 to 0; none when it waits for a tap or is gone. */
    fun share(): Float? {
        if (episode == null || !counting) return null
        return ((UP_NEXT_MS - (now() - since)).coerceIn(0, UP_NEXT_MS)).toFloat() / UP_NEXT_MS
    }

    /** The cross, a seek back from the end, Back: the viewer stays on this film. */
    fun cancel() {
        episode = null
        counting = false
    }

    /** The episode to play now: tapped ([asked]), or its count over. Taken once. */
    fun take(asked: Boolean = false): NextEpisode? {
        val next = episode ?: return null
        if (!asked && (!counting || now() - since < UP_NEXT_MS)) return null
        cancel()
        return next
    }
}

/**
 * What the end of a title offers: in a playlist, the title [after] it, and nothing after the last,
 * never the series' next episode; else the series' [next] episode.
 */
suspend fun offeredAtTheEnd(inPlaylist: Boolean, after: NextEpisode?, next: suspend () -> NextEpisode?): NextEpisode? =
    if (inPlaylist) after else next()
