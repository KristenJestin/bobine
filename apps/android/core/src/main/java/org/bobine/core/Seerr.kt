package org.bobine.core

/**
 * Seerr on the phone (#246), as the screens see it: records of titles, words and TMDb paths, never
 * the API key. The key crosses once, typed in the Settings, into [BobineCore.saveSeerr]; the core
 * hands it to the sealed vault ([SealedTokens]) under a name of its own, and nothing gives it back.
 */
enum class SeerrKind { Movie, Tv }

/** Seerr's address, and whether a key is kept: never the key. */
data class SeerrSettings(val address: String?, val keySaved: Boolean) {
    /** Both there: Discover shows, and the search's last section. */
    val configured: Boolean get() = address != null && keySaved
}

/** What a test of the connection found: `Connected to Seerr 2.7.3.`, and whom requests go as. */
data class SeerrCheck(val line: String, val ownerLine: String?)

/**
 * A title of Seerr in a row: its poster's path on TMDb, its pill (`Pending`), and the library's own
 * item when the server holds it, which a tap opens instead.
 */
data class SeerrCard(
    val kind: SeerrKind,
    val tmdb: Long,
    val title: String,
    val caption: String,
    val poster: String?,
    val status: String?,
    val inLibrary: String?,
)

data class SeerrShelf(val heading: String, val cards: List<SeerrCard>, val error: String? = null)

/** A request of the viewer, and what it says of itself. */
data class SeerrRequest(val card: SeerrCard, val label: String)

data class SeerrPerson(val name: String, val character: String?, val photo: String?)

/** A season a series' request offers: in standard definition, in 4K, or both. */
data class SeerrSeason(val number: Int, val name: String, val episodes: Int, val standard: Boolean = true, val ultraHd: Boolean = false)

/**
 * A title's 4K version, which Seerr keeps apart: its pill (`4K · Pending`), and whether it may be
 * asked for. Only when Seerr has a 4K server and lets the viewer ask in 4K.
 */
data class SeerrUltraHd(val status: String?, val canRequest: Boolean)

/** A title's page: what it is, its state, and what a request may ask for. */
data class SeerrTitle(
    val kind: SeerrKind,
    val tmdb: Long,
    val title: String,
    val facts: String,
    val rating: Float?,
    val overview: String?,
    val genres: List<String>,
    val poster: String?,
    val backdrop: String?,
    val cast: List<SeerrPerson>,
    val status: String?,
    val inLibrary: String?,
    val canRequest: Boolean,
    val seasons: List<SeerrSeason>,
    /** None: nothing of 4K shows. */
    val ultraHd: SeerrUltraHd? = null,
)
