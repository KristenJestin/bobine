package org.bobine.core

/**
 * The watchlist (#338): [toWatch], in the playlist's order, a film or a series as one card that
 * plays its next episode (its `key`), `8 episodes left` under it; then the [watched] titles,
 * `Leaves in 5 days` under each (nothing when they never leave).
 */
data class WatchlistPage(val toWatch: List<Card>, val watched: List<Card>)

/** How long a watched title stays in the watchlist: the setting "Remove watched titles". */
enum class WatchDelay(val label: String) {
    OneDay("After 1 day"),
    SevenDays("After 7 days"),
    ThirtyDays("After 30 days"),
    Never("Never"),
}

/** The Settings' lines: the playlist [chosen], the [delay], and every playlist, the one chosen checked. */
data class WatchlistChoices(val chosen: String?, val delay: WatchDelay, val playlists: List<PlaylistChoice>)
