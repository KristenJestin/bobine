package org.bobine.core

/**
 * What the screens ask of the core (`crates/bobine-mobile`), in plain Kotlin: [RustCore] is the
 * real one, over the generated bindings; the screens' tests use a fake. Every call blocks until the
 * server answers: the screens make them off the main thread. What they browse is in `Browse.kt`:
 * records of ids, titles and image keys, never the token or an address.
 */
interface BobineCore {
    /** Whether a Jellyfin server answers at [address], and its name. */
    fun probe(address: String): Server

    /**
     * Signs in. The password serves this call only; the token the server gives goes to the sealed
     * vault ([SealedTokens]) and nowhere else.
     */
    fun signIn(address: String, user: String, password: String): Account

    /** The account of the last start, when its sealed token is still there: no request. */
    fun restore(): Account?

    /** Asks the server, with the token, who is signed in: [CoreException.signedOut] when it refuses it. */
    fun whoAmI(): Account

    /** Ends the session and forgets the token. */
    fun signOut()

    /** The address of the server signed in, or of the last one. */
    fun lastAddress(): String?

    /** Continue watching, Next up, what each library gained, and the libraries. */
    fun home(): Home

    /** Continue watching, whole: what its See all shows. */
    fun continueWatching(): List<Card>

    /** Next up, whole, not only the Home's row: what its See all shows. */
    fun nextUp(): List<Card>

    /**
     * [limit] posters of [library] in the order and under the filters [ask] names, from [start],
     * or from the first title of its letter, wherever it is (the answer's `start` says where).
     */
    fun library(library: Library, ask: LibraryAsk, start: Int, limit: Int): Posters

    /** The genres and decades [library]'s grid can be narrowed to. */
    fun libraryChoices(library: Library): LibraryChoices

    fun film(id: String): FilmPage

    fun series(id: String): SeriesPage

    /** The episodes of one season, in order. */
    fun episodes(series: String, season: String): List<EpisodeRow>

    /** The films and series whose title holds [query]. */
    fun search(query: String): List<Card>

    /**
     * Marks [id] watched, or no longer: a film, an episode, or a season or a series with each of
     * its episodes (#236).
     */
    fun setWatched(id: String, watched: Boolean)

    /** Puts [id], a film or a series, in the user's list (the server's favourites), or takes it out. */
    fun setFavourite(id: String, favourite: Boolean)

    /**
     * The bytes of an image, [width] pixels wide at most, fetched by the core with the token in a
     * header: the app never sees an image's address.
     */
    fun image(picture: Picture, width: Int): ByteArray

    /**
     * What the series the viewer follows gained since the last check of this account, the session
     * of the last start restored when the app is closed; the first check tells nothing.
     * [CoreException.signedOut] when no one is signed in, or the server ended the session.
     */
    fun checkNewEpisodes(): EpisodesCheck = throw CoreException("no one is signed in", signedOut = true)

    /** The account signed in (`<server id>/<user id>`), as [EpisodesCheck] names it; none signed out. */
    fun accountKey(): String? = null

    // Seerr (#246): nothing of it shows until its address and key are saved.

    /** Seerr's address, and whether its key is kept: no request. */
    fun seerrSettings(): SeerrSettings = SeerrSettings(null, false)

    /**
     * The address and the [key] typed (null: the one kept), tested together, and kept only when Seerr
     * accepts them: a wrong key says so ([CoreException]) and is not kept.
     */
    fun saveSeerr(address: String, key: String?): SeerrCheck = throw CoreException(NO_SEERR)

    /** The Seerr kept, asked again. */
    fun testSeerr(): SeerrCheck = throw CoreException(NO_SEERR)

    /** Forgets Seerr's address and key. */
    fun forgetSeerr() {}

    /** Discover's rows: trending, popular films, popular series, upcoming. */
    fun seerrDiscover(): List<SeerrShelf> = throw CoreException(NO_SEERR)

    /** The viewer's requests, the latest first. */
    fun seerrRequests(): List<SeerrRequest> = throw CoreException(NO_SEERR)

    fun seerrTitle(kind: SeerrKind, tmdb: Long): SeerrTitle = throw CoreException(NO_SEERR)

    /** Asks for a film, or the [seasons] of a series; the title, read again, shows as asked. */
    fun seerrRequest(kind: SeerrKind, tmdb: Long, seasons: List<Int>): SeerrTitle = throw CoreException(NO_SEERR)

    /** "Not on your server": Seerr's titles for [query] the library does not hold; none without Seerr. */
    fun seerrSearch(query: String): List<SeerrCard> = emptyList()

    /** The bytes of a TMDb picture by its [path], fetched by the core without the key. */
    fun seerrImage(path: String, width: Int): ByteArray = throw CoreException(NO_SEERR)
}

/** What a Seerr call says while Seerr is not set up, as the desktop's Settings say it. */
const val NO_SEERR = "Add the address and the API key to connect."

/** A server, as it names itself before anyone signs in. */
data class Server(val name: String, val version: String)

/** Who is signed in, and where. Nothing secret: the token stays sealed in the vault. */
data class Account(val serverName: String, val userName: String)

/**
 * Why the core refused, in a sentence for the user. [signedOut]: the server no longer accepts the
 * token. [unreachable]: the server could not be reached, and trying again may do.
 */
class CoreException(message: String, val signedOut: Boolean = false, val unreachable: Boolean = false) : Exception(message)
