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

    /**
     * The Home the server last gave the account signed in, kept on the phone (#324): no request;
     * none when nothing was kept for it, or what was kept cannot be read.
     */
    fun keptHome(): KeptHome? = null

    /** The titles the top of the Home shows, five at most; none when the server has none to show. */
    fun featured(): List<Featured> = emptyList()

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

    /**
     * The episodes to come of [series] (#355): the rest of the season under way and the first of
     * the next one, at most. None when nothing is known, signed out or the server fails: never an
     * error.
     */
    fun upcomingEpisodes(series: String): List<UpcomingEpisode> = emptyList()

    /** The films and series whose title holds [query]. */
    fun search(query: String): List<Card>

    /** The films and the series [person] took part in, the newest first (#240). */
    fun person(person: String): PersonPage

    /** The collection [film] belongs to, with its other films; null when it is in none. */
    fun collectionOf(film: String): CollectionRow?

    /** Every collection of the server, by name, with its own poster when it has one. */
    fun collections(): List<CollectionCard>

    /** The poster of the first film of [collection] that has one: for a collection with none of its own. */
    fun collectionPoster(collection: String): Picture?

    /** A collection: its backdrop, name, overview, and its films by year. */
    fun collection(collection: String): CollectionPage

    /**
     * Marks [id] watched, or no longer: a film, an episode, or a season or a series with each of
     * its episodes (#236).
     */
    fun setWatched(id: String, watched: Boolean)

    /** Puts [id], a film or a series, in the user's list (the server's favourites), or takes it out. */
    fun setFavourite(id: String, favourite: Boolean)

    /** The favourites alone, the last added first: one request (#284). */
    fun myList(): List<Card>

    /** Every playlist, by name, each with its first posters: the page of the playlists (#294). */
    fun playlists(): List<PlaylistCard>

    /** The ten playlists made last, the last first: the Home's row, one request for each (#294). */
    fun homePlaylists(): List<PlaylistCard>

    /** The titles of the playlist [id], in its order. */
    fun playlist(id: String): List<PlaylistLine>

    /** The playlists, each checked when it holds [item] itself: a series goes in as its episodes. */
    fun playlistChoices(item: String): List<PlaylistChoice>

    /**
     * Puts [item] at the end of [playlist]: what to tell once a [series] went in as its episodes.
     * A refusal says why: `You can't change this playlist.`
     */
    fun addToPlaylist(playlist: String, item: String, series: Boolean): String?

    /** Makes a playlist named [name] that holds [item]. */
    fun createPlaylist(name: String, item: String, series: Boolean): NewPlaylist

    /** Takes the title at [entry] out of [playlist]. */
    fun removeFromPlaylist(playlist: String, entry: String)

    // The watchlist (#338): one of the playlists, chosen in the Settings. With none chosen, nothing
    // of it shows anywhere.

    /**
     * The watchlist read from the server: its watched titles past their day leave it first, so it
     * is asked when its tile or its page is read, never in a loop. None when no playlist is chosen.
     */
    fun watchlist(): WatchlistPage? = null

    /** The Settings' lines: the playlist chosen, the delay, and every playlist to choose from. */
    fun watchlistChoices(): WatchlistChoices = WatchlistChoices(null, WatchDelay.SevenDays, emptyList())

    /** Chooses [playlist] as the watchlist (null: none), its watched titles leaving after [delay]. */
    fun chooseWatchlist(playlist: String?, delay: WatchDelay) {}

    /** Makes an empty playlist named [name] and chooses it as the watchlist: its id. */
    fun makeWatchlist(name: String, delay: WatchDelay): String = throw CoreException("This server cannot make a playlist.")

    /** Whether the watchlist holds the film or the series [item]; null when none is chosen: no button. */
    fun inWatchlist(item: String): Boolean? = null

    /**
     * Whether the watchlist held [item] at its last read, with what the phone changed since: no
     * request, so a title's page and a long press show their button at once. Null while unknown,
     * and with none chosen.
     */
    fun inWatchlistKnown(item: String): Boolean? = null

    /** Puts the film or the series [item] in the watchlist ([on]) or takes it out; one [watched] goes in to be watched again. */
    fun setInWatchlist(item: String, on: Boolean, watched: Boolean) {}

    /** Keep: a watched title goes back to watch until played again. */
    fun keepInWatchlist(item: String) {}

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
    fun checkNewEpisodes(): EpisodesCheck = throw CoreException("No one is signed in. Sign in to go on.", signedOut = true)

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

    /** Asks for a film, or the [seasons] of a series, in 4K when [ultraHd]; the title, read again, shows as asked. */
    fun seerrRequest(kind: SeerrKind, tmdb: Long, seasons: List<Int>, ultraHd: Boolean): SeerrTitle = throw CoreException(NO_SEERR)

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
