package org.bobine.core

/**
 * A series the viewer follows that gained episodes since the last check: one notification,
 * however many episodes. The server's names and an image's key, never an address.
 */
data class NewEpisodes(
    val seriesTitle: String,
    /** "S1 · E4 is available", "3 new episodes". */
    val body: String,
    /** The series' poster, whose bytes [BobineCore.image] fetches. */
    val poster: Picture?,
    val series: String,
    /** The season of the first new episode, which a tap opens the series on. */
    val season: String,
    val episode: String,
)

/** What a check told, and to which account (`<server id>/<user id>`). */
data class EpisodesCheck(val account: String, val gained: List<NewEpisodes>)
