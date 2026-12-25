package org.bobine.app

import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.Card
import org.bobine.core.CollectionCard
import org.bobine.core.CollectionPage
import org.bobine.core.CollectionRow
import org.bobine.core.CoreException
import org.bobine.core.Director
import org.bobine.core.Featured
import org.bobine.core.EpisodeRow
import org.bobine.core.FilmPage
import org.bobine.core.Home
import org.bobine.core.KeptHome
import org.bobine.core.Library
import org.bobine.core.LibraryAsk
import org.bobine.core.LibraryChoices
import org.bobine.core.LibraryKind
import org.bobine.core.LibrarySort
import org.bobine.core.NewPlaylist
import org.bobine.core.Opens
import org.bobine.core.Person
import org.bobine.core.PersonPage
import org.bobine.core.Picture
import org.bobine.core.PictureKind
import org.bobine.core.PlaylistCard
import org.bobine.core.PlaylistChoice
import org.bobine.core.PlaylistLine
import org.bobine.core.Posters
import org.bobine.core.SeasonRow
import org.bobine.core.SeriesPage
import org.bobine.core.Shelf
import org.bobine.core.Track
import org.bobine.core.UpcomingEpisode
import org.bobine.core.Version
import org.bobine.core.WatchDelay
import org.bobine.core.WatchlistChoices
import org.bobine.core.WatchlistPage
import org.bobine.core.SeerrCard
import org.bobine.core.SeerrCheck
import org.bobine.core.SeerrKind
import org.bobine.core.SeerrPerson
import org.bobine.core.SeerrRequest
import org.bobine.core.SeerrSeason
import org.bobine.core.SeerrSettings
import org.bobine.core.SeerrShelf
import org.bobine.core.SeerrTitle
import org.bobine.core.SeerrUltraHd
import org.bobine.core.SealedTokens
import org.bobine.core.Sealer
import org.bobine.core.Server

/** Invented: no real server, user or token. */
const val ADDRESS = "https://media.invalid"
const val USER = "zoe"
const val PASSWORD = "correct horse battery staple"
const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
private const val ACCOUNT = "jellyfin:lighthouse:zoe"

/**
 * The core as the screens see it, over the real [SealedTokens]: it hands the token over as the
 * Rust core does, as bytes to keep, and asks for it back to answer `whoAmI`.
 */
class FakeCore(private val tokens: SealedTokens) : BobineCore {
    private val zoe = Account("Lighthouse", USER)

    /** Where the viewer is in the film, as its page says it: the player changes it. */
    var filmProgress: Float? = 0.18f
    var filmWatched = false

    /** Every episode of the series is watched: nothing next, its first episode to play again. */
    var seriesWatched = false

    override fun probe(address: String) = Server("Lighthouse", "10.10.7")

    override fun signIn(address: String, user: String, password: String): Account {
        if (user != USER || password != PASSWORD) throw CoreException("wrong user name or password")
        tokens.keep(ACCOUNT, TOKEN.toByteArray())
        return zoe
    }

    override fun restore() = tokens.read(ACCOUNT)?.let { zoe }

    override fun whoAmI(): Account {
        val token = tokens.read(ACCOUNT) ?: throw CoreException("No one is signed in. Sign in to go on.", signedOut = true)
        if (String(token) != TOKEN) throw CoreException("Your session has ended. Sign in again.", signedOut = true)
        return zoe
    }

    override fun signOut() {
        tokens.forget(ACCOUNT)
        // As the core does: signing out forgets Seerr's key and address.
        tokens.forget(SEERR_ACCOUNT)
        seerrAddress = null
    }

    override fun lastAddress(): String? = null

    /** What the screens asked, in order: `home`, `library 0`, `search harbour`… */
    val asked: MutableList<String> = CopyOnWriteArrayList()

    /** The next `episodes` fails, as a network that drops for a moment. */
    var failEpisodesOnce = false

    /** A film sorting first is added once the first page of a library has been read. */
    var addedAfterFirstPage = false

    /** When set, the first search waits until the second has answered. */
    var searchGate: CountDownLatch? = null
    private val searches = AtomicInteger()

    /** What the screens marked, in order: `watched f1 true`, `favourite s1 false`. */
    val marked: MutableList<String> = CopyOnWriteArrayList()

    /**
     * Marked watched, or not, since the start: a season's episodes with it. As on Jellyfin, either
     * mark starts the title over: its progress is gone, and it leaves Continue watching.
     */
    val watchedNow: MutableMap<String, Boolean> = Collections.synchronizedMap(mutableMapOf())

    /** The cards of Continue watching and Next up the server says are watched: seen before, started again. */
    @Volatile
    var watchedBefore: Set<String> = emptySet()

    /** A card of Continue watching or Next up with its watched mark as the server has it now. */
    private fun listed(card: Card): Card =
        card.copy(watched = watchedNow[card.key] ?: if (card.key in watchedBefore) true else card.watched)

    /** The favourites. */
    val favourites: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** The server refuses the marks. */
    @Volatile
    var marksFail = false

    /** When set, a mark waits for it: a request on its way. */
    @Volatile
    var markGate: CountDownLatch? = null

    override fun setWatched(id: String, watched: Boolean) {
        markGate?.await(5, TimeUnit.SECONDS)
        marked += "watched $id $watched"
        signedIn()
        if (marksFail) throw CoreException("the server cannot be reached: timed out", unreachable = true)
        (EPISODES[id]?.map { it.id } ?: listOf(id)).forEach { watchedNow[it] = watched }
    }

    override fun setFavourite(id: String, favourite: Boolean) {
        markGate?.await(5, TimeUnit.SECONDS)
        marked += "favourite $id $favourite"
        signedIn()
        if (marksFail) throw CoreException("the server cannot be reached: timed out", unreachable = true)
        if (favourite) favourites += id else favourites -= id
    }

    /** The playlists, in order: their name, and their titles in order. */
    val playlists: MutableMap<String, Pair<String, MutableList<PlaylistLine>>> = Collections.synchronizedMap(
        linkedMapOf(
            RAINY_SUNDAYS to ("Rainy Sundays" to RAINY.toMutableList()),
            WATCHLIST to ("Watchlist" to mutableListOf()),
        ),
    )

    /** The playlists the user may not change: the server answers 403. */
    val forbidden: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** What the screens changed in the playlists, in order: `add p1 f2`, `remove p1 x2`, `create Road trip f1`. */
    val changedPlaylists: MutableList<String> = CopyOnWriteArrayList()
    private var made = 0

    /** Every playlist, by name as the server lists them: each made after the one before it. */
    private fun playlistCards(): List<PlaylistCard> = synchronized(playlists) { playlists.toList() }.mapIndexed { made, (id, playlist) ->
        PlaylistCard(id, playlist.first, playlist.second.size, playlist.second.mapNotNull { it.picture }.take(4), added = made.toLong())
    }.sortedBy { it.name }

    override fun playlists(): List<PlaylistCard> {
        asked += "playlists"
        signedIn()
        return playlistCards()
    }

    /** Held, the Home's playlists answer only once it is let go. */
    @Volatile
    var homePlaylistsGate: CountDownLatch? = null

    override fun homePlaylists(): List<PlaylistCard> {
        asked += "home playlists"
        signedIn()
        homePlaylistsGate?.await(10, TimeUnit.SECONDS)
        return playlistCards().sortedByDescending { it.added }.take(10)
    }

    /** Held, the favourites answer only once it is let go. */
    var myListGate: CountDownLatch? = null

    override fun myList(): List<Card> {
        asked += "myList"
        signedIn()
        myListGate?.await(10, TimeUnit.SECONDS)
        val cards = (FILM_CARDS + SERIES_CARDS + LOW_WATER).associateBy { it.key }
        return synchronized(favourites) { favourites.toList() }.reversed().mapNotNull { cards[it]?.copy(favourite = true) }
    }

    override fun playlist(id: String): List<PlaylistLine> {
        asked += "playlist $id"
        signedIn()
        return playlists[id]?.second?.toList() ?: throw CoreException("The playlist could not be changed.")
    }

    override fun playlistChoices(item: String): List<PlaylistChoice> {
        asked += "playlist choices $item"
        signedIn()
        return synchronized(playlists) { playlists.toList() }.map { (id, playlist) -> PlaylistChoice(id, playlist.first, playlist.second.any { it.id == item }) }
    }

    /** Refused as the core refuses it: the desktop's words. */
    private fun changing(playlist: String) {
        signedIn()
        if (playlist in forbidden) throw CoreException("You can't change this playlist.")
    }

    override fun addToPlaylist(playlist: String, item: String, series: Boolean): String? {
        changedPlaylists += "add $playlist $item"
        changing(playlist)
        val lines = if (series) SERIES_LINES else listOf(line(item))
        playlists.getValue(playlist).second += lines
        return if (series) "Added ${lines.size} episodes." else null
    }

    override fun createPlaylist(name: String, item: String, series: Boolean): NewPlaylist {
        changedPlaylists += "create $name $item"
        signedIn()
        val id = "new-${++made}"
        val lines = if (series) SERIES_LINES else listOf(line(item))
        playlists[id] = name to lines.toMutableList()
        return NewPlaylist(id, if (series) "Added ${lines.size} episodes." else null)
    }

    override fun removeFromPlaylist(playlist: String, entry: String) {
        changedPlaylists += "remove $playlist $entry"
        changing(playlist)
        playlists.getValue(playlist).second.removeAll { it.entry == entry }
    }

    // The watchlist (#338): none chosen unless a test chooses one.

    /** The playlist chosen as the watchlist, and how long its watched titles stay. */
    @Volatile
    var watchlistChosen: String? = null

    @Volatile
    var watchlistDelay = WatchDelay.SevenDays

    /** What the watchlist holds, as its page shows it once chosen. */
    @Volatile
    var watchlistPage: WatchlistPage = WATCHLIST_PAGE

    /** The films and series in it, as its button says. */
    val watchlistHeld: MutableSet<String> = Collections.synchronizedSet(mutableSetOf("f2", "f3", "s1", "f1"))

    /** The server cannot be reached: the watchlist is neither read nor changed. */
    @Volatile
    var watchlistFails = false

    /** Held, the watchlist answers only once it is let go: a slow server. */
    @Volatile
    var watchlistGate: CountDownLatch? = null

    private fun watchlistAnswers() {
        signedIn()
        if (watchlistFails) throw CoreException("The server cannot be reached. Check the network.", unreachable = true)
    }

    override fun watchlist(): WatchlistPage? {
        asked += "watchlist"
        watchlistGate?.await(10, TimeUnit.SECONDS)
        watchlistAnswers()
        return watchlistPage.takeIf { watchlistChosen != null }
    }

    override fun watchlistChoices(): WatchlistChoices {
        asked += "watchlist choices"
        watchlistAnswers()
        val playlists = synchronized(playlists) { playlists.toList() }.map { (id, playlist) -> PlaylistChoice(id, playlist.first, id == watchlistChosen) }
        return WatchlistChoices(watchlistChosen, watchlistDelay, playlists)
    }

    override fun chooseWatchlist(playlist: String?, delay: WatchDelay) {
        asked += "choose watchlist $playlist $delay"
        watchlistAnswers()
        watchlistChosen = playlist
        watchlistDelay = delay
    }

    override fun makeWatchlist(name: String, delay: WatchDelay): String {
        asked += "make watchlist $name"
        watchlistAnswers()
        val id = "new-${++made}"
        playlists[id] = name to mutableListOf()
        watchlistChosen = id
        watchlistDelay = delay
        return id
    }

    /** Held, the server says whether the watchlist holds a title only once it is let go. */
    @Volatile
    var inWatchlistGate: CountDownLatch? = null

    /** What the last read of the watchlist held, as the core keeps it: none known unless a test says. */
    @Volatile
    var watchlistKnown: Set<String>? = null

    override fun inWatchlist(item: String): Boolean? {
        asked += "in watchlist $item"
        inWatchlistGate?.await(10, TimeUnit.SECONDS)
        watchlistAnswers()
        return if (watchlistChosen == null) null else item in watchlistHeld
    }

    override fun inWatchlistKnown(item: String): Boolean? = watchlistKnown?.let { item in it }

    override fun setInWatchlist(item: String, on: Boolean, watched: Boolean) {
        markGate?.await(5, TimeUnit.SECONDS)
        marked += "watchlist $item $on"
        watchlistAnswers()
        if (marksFail) throw CoreException("the server cannot be reached: timed out", unreachable = true)
        if (on) watchlistHeld += item else watchlistHeld -= item
    }

    override fun keepInWatchlist(item: String) {
        marked += "keep $item"
        watchlistAnswers()
    }

    /** The account signed in, whose Home's order is kept apart (#284): none, unless a test names one. */
    @Volatile
    var account: String? = null

    override fun accountKey(): String? = account

    /** Held, the Home answers only once it is let go: a slow server, or one on mobile data. */
    @Volatile
    var homeGate: CountDownLatch? = null

    /** The Home kept at the last start (#324): none, unless a test keeps one. */
    @Volatile
    var kept: KeptHome? = null

    override fun keptHome(): KeptHome? = kept

    /** When set, the Home fails with these words: a server that drops for a moment. */
    @Volatile
    var homeFails: String? = null

    override fun home(): Home {
        asked += "home"
        homeGate?.await(10, TimeUnit.SECONDS)
        signedIn()
        homeFails?.let { throw CoreException(it) }
        return Home(
            // A title marked either way starts over: it leaves Continue watching, as on the server.
            continueWatching = listOf(HARBOUR_STARTED, LOW_WATER).filterNot { it.key in watchedNow }.map(::listed),
            nextUp = listOf(GLASS_ORCHARD).map(::listed),
            recentlyAdded = listOf(Shelf(FILMS, FILM_CARDS.take(3)), Shelf(SERIES, emptyList())),
            libraries = listOf(FILMS, SERIES),
            collections = true,
        )
    }

    /** The titles the top of the Home shows: none, and the rows start at the top. */
    @Volatile
    var featuredTitles: List<Featured> = FEATURED

    /** When set, the top's titles wait until it opens: a slow answer. */
    @Volatile
    var featuredGate: CountDownLatch? = null

    override fun featured(): List<Featured> {
        asked += "featured"
        signedIn()
        featuredGate?.await(10, TimeUnit.SECONDS)
        return featuredTitles
    }

    override fun continueWatching(): List<Card> {
        asked += "continue watching"
        signedIn()
        return home().continueWatching
    }

    override fun nextUp(): List<Card> {
        asked += "next up"
        signedIn()
        return NEXT_UP.map(::listed)
    }

    /** When set, a library asked under a genre waits until it opens: a slow answer. */
    @Volatile
    var libraryGate: CountDownLatch? = null

    /**
     * A library's posters as a server gives them, filtered over the whole library: a film of an even
     * number is a drama, an odd one a mystery; every fifth one was watched. By title they come in
     * the list's order, five titles under each letter from A.
     */
    override fun library(library: Library, ask: LibraryAsk, start: Int, limit: Int): Posters {
        val asking = listOfNotNull(
            ask.sort.takeIf { it != LibrarySort.Title }?.name,
            ask.genre,
            ask.decade?.let { "${it}s" },
            "unwatched".takeIf { ask.unwatched },
            ask.letter?.let { "letter $it" },
        )
        asked += (listOf("library $start") + asking).joinToString(" ")
        signedIn()
        if (ask.genre != null) libraryGate?.await(5, TimeUnit.SECONDS)
        val whole = if (library.kind == LibraryKind.Films) FILM_CARDS else SERIES_CARDS
        if (addedAfterFirstPage && start > 0 && ask == LibraryAsk()) {
            // Every title moved one place down: the last of the first page comes again.
            val now = listOf(film(0, "An Added Film", 2025)) + whole
            return Posters(now.drop(start).take(limit), now.size, start)
        }
        val all = whole
            .filter { ask.genre == null || genreOf(it) == ask.genre }
            .filter { card -> ask.decade?.let { yearOf(card) / 10 * 10 == it } ?: true }
            .filter { !ask.unwatched || !watched(it) }
            .let { cards ->
                when (ask.sort) {
                    LibrarySort.Title -> cards
                    LibrarySort.Added -> cards.reversed()
                    LibrarySort.Year -> cards.sortedByDescending(::yearOf)
                    LibrarySort.Rating -> cards.sortedByDescending(::ratingOf)
                }
            }
        val from = ask.letter?.let { if (it == '#') 0 else minOf((it - 'A') * 5, all.size) } ?: start
        return Posters(all.drop(from).take(limit), all.size, from)
    }

    override fun libraryChoices(library: Library): LibraryChoices {
        asked += "choices"
        signedIn()
        val whole = if (library.kind == LibraryKind.Films) FILM_CARDS else SERIES_CARDS
        return LibraryChoices(whole.map(::genreOf).distinct().sorted(), whole.map { yearOf(it) / 10 * 10 }.distinct().sortedDescending())
    }

    override fun film(id: String): FilmPage {
        asked += "film $id"
        signedIn()
        return FilmPage(
            id = id,
            title = "The Quiet Harbour",
            year = 1998,
            rating = 7.4f,
            minutes = 110,
            ageRating = "PG-13",
            genres = listOf("Drama", "Mystery"),
            directors = listOf(Director("p1", "Ines Varga"), Director(null, "Oskar Mint")),
            overview = "A lighthouse keeper finds a boat with no crew.",
            poster = Picture(id, PictureKind.Primary, "poster-qh"),
            backdrop = Picture(id, PictureKind.Backdrop, "backdrop-qh"),
            progress = filmProgress.takeUnless { id in watchedNow },
            watched = watchedNow[id] ?: filmWatched,
            versions = listOf(
                Version("v4k", "4K HDR10", listOf(Track("English", "TrueHD 7.1"), Track("French", "AC-3 5.1")), listOf(Track("English", "SRT"), Track("French", "PGS · forced"))),
                Version("v1080", "1080p", listOf(Track("English", "AAC 2.0")), emptyList()),
            ),
            cast = listOf(Person("p2", "Tomas Brell", "Keeper", null), Person("p3", "Lena Sato", null, null)),
            favourite = id in favourites,
        )
    }

    override fun series(id: String): SeriesPage {
        asked += "series $id"
        signedIn()
        return SeriesPage(
            id = id,
            title = "Tidewater",
            year = 2021,
            endYear = 2024,
            rating = 8.1f,
            ageRating = "TV-14",
            genres = listOf("Drama"),
            overview = "A fishing town and its tides.",
            poster = Picture(id, PictureKind.Primary, "poster-tw"),
            backdrop = null,
            cast = emptyList(),
            seasons = listOf(SeasonRow(SEASON_1, "Season 1", 0, number = 1), SeasonRow(SEASON_2, "Season 2", 2, number = 2)),
            next = if (seriesWatched) null else EPISODES.getValue(SEASON_2).first(),
            favourite = id in favourites,
            again = if (seriesWatched) EPISODES.getValue(SEASON_1).first() else null,
        )
    }

    override fun episodes(series: String, season: String): List<EpisodeRow> {
        asked += "episodes $season"
        signedIn()
        if (failEpisodesOnce) {
            failEpisodesOnce = false
            throw CoreException("the server cannot be reached: timed out")
        }
        return EPISODES[season].orEmpty().map { episode ->
            (watchedNow[episode.id]?.let { episode.copy(watched = it, progress = null) } ?: episode).copy(favourite = episode.id in favourites)
        }
    }

    /** The episodes to come of the series, as the core says them (#355): none by default. */
    @Volatile
    var upcoming: List<UpcomingEpisode> = emptyList()

    override fun upcomingEpisodes(series: String): List<UpcomingEpisode> {
        asked += "upcoming $series"
        return upcoming
    }

    override fun search(query: String): List<Card> {
        asked += "search $query"
        signedIn()
        val gate = searchGate
        val order = searches.getAndIncrement()
        if (gate != null && order == 0) gate.await(5, TimeUnit.SECONDS)
        val found = (FILM_CARDS + SERIES_CARDS).filter { it.title.contains(query.trim(), ignoreCase = true) }
        if (order > 0) gate?.countDown()
        return found
    }

    override fun person(person: String): PersonPage {
        asked += "person $person"
        signedIn()
        return PersonPage(films = listOf(film(8, "Northbound", 2019), QUIET_HARBOUR).now(), series = SERIES_CARDS.take(1))
    }

    /** The cards as the server has them now: watched as marked since the start. */
    private fun List<Card>.now() = map { card -> watchedNow[card.key]?.let { card.copy(watched = it) } ?: card }

    /** The collection lookup fails, as a server that drops it. */
    @Volatile
    var collectionFails = false

    /** When set, the collection lookup waits for it: a slow look through every collection. */
    @Volatile
    var collectionGate: CountDownLatch? = null

    override fun collectionOf(film: String): CollectionRow? {
        collectionGate?.await(5, TimeUnit.SECONDS)
        asked += "collection of $film"
        signedIn()
        if (collectionFails) throw CoreException("the server cannot be reached: timed out", unreachable = true)
        return if (film == QUIET_HARBOUR.id) HARBOUR_TRILOGY.copy(films = HARBOUR_TRILOGY.films.drop(1).now()) else null
    }

    override fun collections(): List<CollectionCard> {
        asked += "collections"
        signedIn()
        return COLLECTIONS
    }

    override fun collectionPoster(collection: String): Picture? {
        asked += "collection poster $collection"
        signedIn()
        return if (collection == "c2") Picture("f9", PictureKind.Primary, "poster-9") else null
    }

    override fun collection(collection: String): CollectionPage {
        asked += "collection $collection"
        signedIn()
        return CollectionPage(
            collection,
            HARBOUR_TRILOGY.name,
            "A lighthouse, a return, and the lights that follow.",
            Picture(collection, PictureKind.Backdrop, "backdrop-$collection"),
            HARBOUR_TRILOGY.films.now(),
        )
    }

    /** What the server answers for an image, by its tag: nothing when not given. */
    val images: MutableMap<String, ByteArray> = Collections.synchronizedMap(mutableMapOf())

    override fun image(picture: Picture, width: Int): ByteArray {
        asked += "image ${picture.tag}"
        signedIn()
        return images[picture.tag] ?: ByteArray(0)
    }

    // Seerr (#246), invented, as the core's fake Seerr: the key sealed as the token is, under a name
    // of its own.

    /** Seerr's address, once Seerr accepted it. */
    @Volatile
    var seerrAddress: String? = null

    /** The viewer may ask for no more films. */
    @Volatile
    var seerrQuotaReached = false

    /** Seerr has a 4K server and lets the viewer ask in 4K. */
    @Volatile
    var seerr4k = false

    /** What was asked of Seerr, in order: `movie 9003`, `tv 7002 [1, 3]`, `movie 9003 4K`. */
    val seerrAsked: MutableList<String> = CopyOnWriteArrayList()

    /** The titles asked for so far: pending from then on. */
    private val seerrPending: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())

    /** The seasons asked for so far, by series. */
    private val seerrSeasonsAsked: MutableMap<Long, Set<Int>> = Collections.synchronizedMap(mutableMapOf())

    /** The same in 4K, kept apart as Seerr keeps them. */
    private val seerrPending4k: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())
    private val seerrSeasonsAsked4k: MutableMap<Long, Set<Int>> = Collections.synchronizedMap(mutableMapOf())

    /** Forgetting Seerr fails: the address file cannot be written. */
    @Volatile
    var seerrForgetFails = false

    override fun seerrSettings(): SeerrSettings {
        signedIn()
        return SeerrSettings(seerrAddress, tokens.read(SEERR_ACCOUNT) != null)
    }

    override fun saveSeerr(address: String, key: String?): SeerrCheck {
        signedIn()
        val typed = key?.trim()?.ifEmpty { null }
        if (typed == null && tokens.read(SEERR_ACCOUNT) == null) throw CoreException("Add the API key to connect.")
        if (address.isBlank()) throw CoreException("Add the address to connect.")
        if (typed != null && typed != SEERR_KEY) throw CoreException("Seerr refused the API key.")
        if (typed != null) tokens.keep(SEERR_ACCOUNT, typed.toByteArray())
        seerrAddress = address.trim()
        return SeerrCheck("Connected to Seerr 2.7.3.", null)
    }

    override fun testSeerr(): SeerrCheck {
        seerr()
        return SeerrCheck("Connected to Seerr 2.7.3.", null)
    }

    override fun forgetSeerr() {
        if (seerrForgetFails) throw CoreException("Seerr's address cannot be kept: no space left")
        tokens.forget(SEERR_ACCOUNT)
        seerrAddress = null
    }

    override fun seerrDiscover(): List<SeerrShelf> {
        seerr()
        val all = SEERR_TITLES.map { seerrCard(it) }
        return listOf(
            SeerrShelf("Trending", all),
            SeerrShelf("Popular films", all.filter { it.kind == SeerrKind.Movie }),
            SeerrShelf("Popular series", all.filter { it.kind == SeerrKind.Tv }),
            SeerrShelf("Upcoming", emptyList()),
        )
    }

    override fun seerrRequests(): List<SeerrRequest> {
        seerr()
        return seerrPending.mapNotNull { id -> SEERR_TITLES.find { it.tmdb == id } }.map { SeerrRequest(seerrCard(it), "Pending") }
    }

    override fun seerrTitle(kind: SeerrKind, tmdb: Long): SeerrTitle {
        seerr()
        return seerrPage(SEERR_TITLES.first { it.kind == kind && it.tmdb == tmdb })
    }

    override fun seerrRequest(kind: SeerrKind, tmdb: Long, seasons: List<Int>, ultraHd: Boolean): SeerrTitle {
        seerr()
        seerrAsked += (if (kind == SeerrKind.Movie) "movie $tmdb" else "tv $tmdb $seasons") + if (ultraHd) " 4K" else ""
        if (kind == SeerrKind.Movie && seerrQuotaReached) throw CoreException("Your request quota is reached.")
        if (ultraHd && !seerr4k) throw CoreException("Seerr refused this action for your account.")
        val pending = if (ultraHd) seerrPending4k else seerrPending
        val asked = if (ultraHd) seerrSeasonsAsked4k else seerrSeasonsAsked
        if (tmdb in pending && kind == SeerrKind.Movie) throw CoreException("It was requested already.")
        pending += tmdb
        if (kind == SeerrKind.Tv) asked[tmdb] = asked[tmdb].orEmpty() + seasons
        return seerrPage(SEERR_TITLES.first { it.kind == kind && it.tmdb == tmdb })
    }

    override fun seerrSearch(query: String): List<SeerrCard> {
        if (seerrAddress == null || tokens.read(SEERR_ACCOUNT) == null) return emptyList()
        seerrAsked += "search ${query.trim()}"
        return SEERR_TITLES.filter { it.title.contains(query.trim(), ignoreCase = true) && it.inLibrary == null }.map { seerrCard(it) }
    }

    override fun seerrImage(path: String, width: Int): ByteArray {
        seerr()
        return images[path] ?: ByteArray(0)
    }

    private fun seerr() {
        signedIn()
        if (seerrAddress == null || tokens.read(SEERR_ACCOUNT) == null) throw CoreException("Add the address and the API key to connect.")
    }

    private fun seerrCard(title: SeerrTitle) = SeerrCard(
        title.kind,
        title.tmdb,
        title.title,
        "${title.facts.take(4)} · ${if (title.kind == SeerrKind.Movie) "Film" else "Series"}",
        title.poster,
        if (title.inLibrary != null) "In library" else if (title.tmdb in seerrPending) "Pending" else title.status,
        title.inLibrary,
    )

    /**
     * A title asked for is pending; a series offers the seasons not asked for yet. With [seerr4k],
     * the same of its 4K version, apart.
     */
    private fun seerrPage(title: SeerrTitle): SeerrTitle {
        val pending = title.tmdb in seerrPending
        val pending4k = title.tmdb in seerrPending4k
        if (!pending && !seerr4k) return title
        val asked = seerrSeasonsAsked[title.tmdb].orEmpty()
        val asked4k = seerrSeasonsAsked4k[title.tmdb].orEmpty()
        val seasons = title.seasons
            .map { it.copy(standard = it.number !in asked, ultraHd = seerr4k && it.number !in asked4k) }
            .filter { it.standard || it.ultraHd }
        val ultraHd = if (seerr4k && title.inLibrary == null) {
            SeerrUltraHd(if (pending4k) "4K · Pending" else null, if (title.kind == SeerrKind.Movie) !pending4k else seasons.any { it.ultraHd })
        } else {
            null
        }
        return title.copy(
            status = if (pending) "Pending" else title.status,
            canRequest = if (pending) title.kind == SeerrKind.Tv && seasons.any { it.standard } else title.canRequest,
            seasons = seasons,
            ultraHd = ultraHd,
        )
    }

    private fun signedIn() {
        val token = tokens.read(ACCOUNT) ?: throw CoreException("No one is signed in. Sign in to go on.", signedOut = true)
        if (String(token) != TOKEN) throw CoreException("Your session has ended. Sign in again.", signedOut = true)
    }

    companion object {
        private fun number(card: Card) = card.key.drop(1).toInt()

        fun genreOf(card: Card) = if (number(card) % 2 == 0) "Drama" else "Mystery"

        fun yearOf(card: Card) = card.caption!!.take(4).toInt()

        fun watched(card: Card) = number(card) % 5 == 0

        /** Its rating, out of 100: a shuffle of the list's order. */
        fun ratingOf(card: Card) = number(card) * 37 % 100

        /** Seerr's key, invented; the core's vault keeps it under a name of its own. */
        const val SEERR_KEY = "seerr-k3y-5f0c9a7d2e4b6180"
        private const val SEERR_ACCOUNT = "seerr-api-key:lighthouse:zoe"
        const val HARBOUR_NIGHTS = 9003L
        const val COPPER_COAST = 7002L
        const val QUIET_HARBOUR_TMDB = 9001L

        private fun invented(kind: SeerrKind, tmdb: Long, title: String, facts: String, status: String?, inLibrary: String?, seasons: List<SeerrSeason> = emptyList()) =
            SeerrTitle(
                kind, tmdb, title, facts, 7.1f, "An invented title called $title.", listOf("Drama"), "/poster-$tmdb.jpg", "/backdrop-$tmdb.jpg",
                listOf(SeerrPerson("Ines Varga", "The keeper", "/ines.jpg")), status, inLibrary,
                canRequest = inLibrary == null && status == null, seasons = seasons,
            )

        /** Seerr's titles: one the server holds, one nobody asked for, one pending, a series of three seasons. */
        val SEERR_TITLES = listOf(
            invented(SeerrKind.Movie, QUIET_HARBOUR_TMDB, "The Quiet Harbour", "1998 · 1h 50m", "Available", inLibrary = "f1"),
            invented(SeerrKind.Movie, HARBOUR_NIGHTS, "Harbour Nights", "2022 · 1h 52m", null, null),
            invented(SeerrKind.Movie, 9005L, "Paper Moons", "2023 · 1h 40m", "Pending", null),
            invented(
                SeerrKind.Tv, COPPER_COAST, "Copper Coast", "2024 · 3 seasons", null, null,
                listOf(SeerrSeason(1, "Season 1", 8), SeerrSeason(2, "Season 2", 8), SeerrSeason(3, "Season 3", 10)),
            ),
        )

        val FILMS = Library("11111111111111111111111111111111", "Films", LibraryKind.Films)
        val SERIES = Library("22222222222222222222222222222222", "Series", LibraryKind.Series)
        const val SEASON_1 = "5e000000000000000000000000000001"
        const val SEASON_2 = "5e000000000000000000000000000002"

        fun film(n: Int, title: String, year: Int) = Card(
            "f$n", Opens.Film, "f$n", title, "$year", Picture("f$n", PictureKind.Primary, "poster-$n"), null,
            favourite = false, watched = false, year = year, sortTitle = title.removePrefix("The "),
        )

        private fun series(n: Int, title: String, years: String) = Card(
            "s$n", Opens.Series, "s$n", title, years, Picture("s$n", PictureKind.Primary, "poster-s$n"), null,
            year = years.take(4).toInt(), sortTitle = title.removePrefix("The "),
        )

        /** A library of 130 films: more than two pages of the grid. */
        val FILM_CARDS = listOf(film(1, "The Quiet Harbour", 1998), film(2, "Amber Fields", 2011), film(3, "Copper Sky", 1987)) +
            (4..130).map { film(it, "Invented Film $it", 1950 + it % 70) }
        val QUIET_HARBOUR = FILM_CARDS.first()
        val SERIES_CARDS = listOf(series(1, "Tidewater", "2021–2024"), series(2, "Glass Orchard", "2023"), series(3, "Harbour Lights", "2016"))
        val LOW_WATER = Card(
            "e21", Opens.Series, "s1", "Tidewater", "S2 · E1 · Low Water", null, 0.23f, watched = false,
            wide = Picture("e21", PictureKind.Primary, "still-lw"), left = "S2 · E1 · 40m left", season = SEASON_2,
        )

        /** The Quiet Harbour as Continue watching gives it: started, with its backdrop and the time left. */
        val HARBOUR_STARTED = QUIET_HARBOUR.copy(progress = 0.18f, wide = Picture("f1", PictureKind.Backdrop, "backdrop-1"), left = "1h 30m left")
        val GLASS_ORCHARD = Card("e31", Opens.Series, "s2", "Glass Orchard", "S1 · E4 · The Long Table", null, null)

        /** Next up whole: more than the Home's row shows. */
        val NEXT_UP = listOf(GLASS_ORCHARD) +
            (4..28).map { Card("e$it", Opens.Series, "s$it", "Invented Series $it", "S1 · E2 · Invented", null, null) }

        private fun episode(season: String, s: Int, n: Int, title: String, progress: Float? = null, watched: Boolean = false) =
            EpisodeRow("e$s$n", season, s, n, title, null, null, 52, progress, watched)

        const val RAINY_SUNDAYS = "p1"
        const val WATCHLIST = "p2"

        /**
         * The watchlist (#338): two films and a series to watch (the series by its next episode),
         * and a film watched, leaving in 5 days.
         */
        val WATCHLIST_PAGE = WatchlistPage(
            toWatch = listOf(
                FILM_CARDS[1],
                FILM_CARDS[2],
                LOW_WATER.copy(caption = "8 episodes left", poster = Picture("s1", PictureKind.Primary, "poster-s1")),
            ),
            watched = listOf(QUIET_HARBOUR.copy(caption = "Leaves in 5 days", watched = true)),
        )

        /** A title of a playlist, at the place `x<id>`. */
        fun line(id: String, watched: Boolean = false, progress: Float? = null): PlaylistLine {
            val card = (FILM_CARDS + SERIES_CARDS).firstOrNull { it.key == id }
            return PlaylistLine(
                entry = "x$id",
                id = id,
                opens = Opens.Film,
                page = id,
                season = null,
                title = card?.title ?: "Invented $id",
                caption = card?.caption.orEmpty(),
                picture = card?.poster,
                progress = progress,
                watched = watched,
            )
        }

        /** Rainy Sundays: The Quiet Harbour, watched; Low Water, started; Copper Sky. */
        val RAINY = listOf(
            line("f1", watched = true),
            PlaylistLine("xe21", "e21", Opens.Series, "s1", SEASON_2, "Tidewater", "S2 · E1 · Low Water", null, 0.23f, false),
            line("f3"),
        )

        /** What a series puts in a playlist: its episodes. */
        val SERIES_LINES = listOf(
            PlaylistLine("xe11", "e11", Opens.Series, "s1", SEASON_1, "Tidewater", "S1 · E1 · First Light", null, null, false),
            PlaylistLine("xe12", "e12", Opens.Series, "s1", SEASON_1, "Tidewater", "S1 · E2 · Salt", null, null, false),
        )

        /** The Quiet Harbour's collection, its films by year. */
        val HARBOUR_TRILOGY = CollectionRow(
            "c1",
            "Harbour Trilogy",
            listOf(FILM_CARDS.first(), film(6, "Return to the Harbour", 2002), film(7, "Harbour Lights", 2006)),
        )

        /** One with its own poster, one whose first film has one, one with none at all. */
        val COLLECTIONS = listOf(
            CollectionCard("c1", "Harbour Trilogy", 3, Picture("c1", PictureKind.Primary, "poster-c1")),
            CollectionCard("c2", "Lone Wolves", null, null),
            CollectionCard("c3", "Paper Moons", 0, null),
        )

        /** The top of the Home: a film started, a series, a film not started. */
        val FEATURED = listOf(
            Featured("f1", Opens.Film, "The Quiet Harbour", Picture("f1", PictureKind.Logo, "logo-1"), Picture("f1", PictureKind.Backdrop, "backdrop-1"), listOf("1998", "★ 7.4", "1h 50m", "PG-13"), "Resume from 20m"),
            Featured("s1", Opens.Series, "Tidewater", null, Picture("s1", PictureKind.Backdrop, "backdrop-s1"), listOf("2021", "★ 8.4", "TV-MA"), "Play"),
            Featured("f3", Opens.Film, "Copper Sky", null, Picture("f3", PictureKind.Backdrop, "backdrop-3"), listOf("1987", "1h 43m"), "Play"),
        )

        val EPISODES = mapOf(
            SEASON_1 to listOf(episode(SEASON_1, 1, 1, "First Light", watched = true), episode(SEASON_1, 1, 2, "Salt", watched = true)),
            SEASON_2 to listOf(episode(SEASON_2, 2, 1, "Low Water", progress = 0.23f), episode(SEASON_2, 2, 2, "Bell Tower")),
        )
    }
}

/**
 * The Keystore's stand-in (Robolectric has no AndroidKeyStore): a reversible scrambling, so what it
 * seals never shows the token, and only it opens it again.
 */
class FakeSealer : Sealer {
    override fun seal(plain: ByteArray) = MARK + plain.map { (it.toInt() xor 0x5a).toByte() }.reversed()

    override fun open(sealed: ByteArray): ByteArray {
        check(sealed.take(MARK.size) == MARK.toList()) { "not sealed by this sealer" }
        return sealed.drop(MARK.size).reversed().map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    private companion object {
        val MARK = "sealed:".toByteArray()
    }
}
