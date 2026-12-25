package org.bobine.core

/** Which picture of an item. */
enum class PictureKind { Primary, Backdrop, Logo }

/**
 * An image the server holds, by its item, kind and tag (which changes when the image does): what
 * [BobineCore.image] fetches, and the image cache's key. No address: the core fetches the bytes.
 */
data class Picture(val item: String, val kind: PictureKind, val tag: String)

/** Which page a card opens. */
enum class Opens { Film, Series }

/**
 * A poster in a row, a grid or the search. [key] is the item's own id (unique in a list); an
 * episode is shown by its series, which [id] names and the card opens.
 */
data class Card(
    val key: String,
    val opens: Opens,
    val id: String,
    val title: String,
    val caption: String?,
    val poster: Picture?,
    /** From 0 to 1, when it was started and not finished. */
    val progress: Float?,
    /**
     * The item ([key]) is in the user's list, an episode its own mark (#327): unknown (null) for a
     * series handed through one of its seasons.
     */
    val favourite: Boolean? = null,
    /** The item ([key]) is watched, a series every episode of it: unknown (null) as above. */
    val watched: Boolean? = null,
    /** The year a film came out, a series began; none for an episode. */
    val year: Int? = null,
    /** The title as a library sorts it, without its leading article: [title] when the core said none. */
    val sortTitle: String? = null,
    /** Its wide picture, which Continue watching shows (#284): an episode's still, a film's backdrop. */
    val wide: Picture? = null,
    /** What is left of it once started, under its wide card: `1h 12m left`, `S2 · E1 · 18m left`. */
    val left: String? = null,
    /** An episode's season, which its series' page opens on from the Favorites (#327). */
    val season: String? = null,
)

enum class LibraryKind { Films, Series }

data class Library(val id: String, val name: String, val kind: LibraryKind)

/** What a library gained lately. */
data class Shelf(val library: Library, val cards: List<Card>)

data class Home(
    val continueWatching: List<Card>,
    val nextUp: List<Card>,
    val recentlyAdded: List<Shelf>,
    val libraries: List<Library>,
    /** The server has collections: the libraries' pills end with Collections (#240). */
    val collections: Boolean = false,
)

/**
 * The last Home, kept on the phone (#324): shown at once at the next start, with the rows asked
 * beside it ([featured], [myList], [playlists]), so that none comes late and pushes the others.
 */
data class KeptHome(
    val home: Home,
    val featured: List<Featured>,
    val myList: List<Card>,
    val playlists: List<PlaylistCard>,
    /** The watchlist as last read (#338): its tile, and its page with no server; none when none is chosen. */
    val watchlist: WatchlistPage? = null,
)

/**
 * A title the top of the Home shows (#238), on its [backdrop]: its [logo] in place of its [title]
 * when the server has one, its [facts] apart (`1998`, `★ 7.4`, `1h 50m`, `PG-13`), and what its
 * Play says ([play]: `Resume from 20m` for a film started).
 */
data class Featured(
    val id: String,
    val opens: Opens,
    val title: String,
    val logo: Picture?,
    val backdrop: Picture?,
    val facts: List<String>,
    val play: String,
)

/**
 * One page of a library's posters, and how many there are in all; [start] is where its first card
 * stands in the whole library (the first title of the letter asked, after a jump).
 */
data class Posters(val cards: List<Card>, val total: Int, val start: Int = 0)

/** How a library's grid is ordered, each way in the desktop's direction. */
enum class LibrarySort(val label: String) {
    Added("Date added"),
    Title("Title"),
    Year("Release year"),
    Rating("Rating"),
}

/**
 * What a library's grid asks: its order and what narrows it, which the server applies over the
 * whole library, and the [letter] (`A` to `Z`, or `#`) its page starts at.
 */
data class LibraryAsk(
    val sort: LibrarySort = LibrarySort.Title,
    val unwatched: Boolean = false,
    val genre: String? = null,
    /** The first year of a decade, `1990` for the nineties. */
    val decade: Int? = null,
    val letter: Char? = null,
) {
    /** Whether anything narrows the grid. */
    val narrowed: Boolean get() = unwatched || genre != null || decade != null
}

/** What a library's grid can be narrowed to: its genres, its decades the latest first. */
data class LibraryChoices(val genres: List<String>, val decades: List<Int>)

data class Person(val id: String, val name: String, val role: String?, val photo: Picture?)

/** A film's director, with the [id] that opens their page when the server gives one. */
data class Director(val id: String?, val name: String)

/** What a person took part in on this server, the newest first (#240). */
data class PersonPage(val films: List<Card>, val series: List<Card>)

/** The collection a film belongs to, with its other [films], by year. */
data class CollectionRow(val id: String, val name: String, val films: List<Card>)

/**
 * A collection in the grid of them all: its own [poster], none when it has none (then its first
 * film's is asked: [BobineCore.collectionPoster]), and how many [films] it holds, when known.
 */
data class CollectionCard(val id: String, val name: String, val films: Int?, val poster: Picture?)

/** A collection's page: its films by year. */
data class CollectionPage(val id: String, val name: String, val overview: String?, val backdrop: Picture?, val films: List<Card>)

/**
 * The trailer a film's or a series' page offers (#245): the file the server holds, played in the
 * app's player ([ServerPlayer.trailer]), or a page of YouTube or Vimeo over `https`, which the
 * phone's own app for it opens.
 */
sealed interface Trailer {
    data object Server : Trailer

    data class Web(val address: String) : Trailer
}

/** One version of a film, `4K HDR10`, with its tracks. */
data class Version(val id: String, val name: String, val audio: List<Track>, val subtitles: List<Track>)

/** A track as the core names it, in two parts (#283): `English` and `TrueHD 7.1`, `Unknown language #2` and `PGS`. */
data class Track(val language: String, val format: String)

data class FilmPage(
    val id: String,
    val title: String,
    val year: Int?,
    val rating: Float?,
    val minutes: Int?,
    val ageRating: String?,
    val genres: List<String>,
    val directors: List<Director>,
    val overview: String?,
    val poster: Picture?,
    val backdrop: Picture?,
    val progress: Float?,
    val watched: Boolean,
    val versions: List<Version>,
    val cast: List<Person>,
    /** In the user's list. */
    val favourite: Boolean = false,
    /** The server lets the user download it: the page shows Download (#149). */
    val downloadable: Boolean = false,
    val trailer: Trailer? = null,
    /** The titles the server suggests beside it, the page's last row (#374). */
    val similar: List<Card> = emptyList(),
    /** The title drawn as an image, when the server has one: shown in place of the title (#373). */
    val logo: Picture? = null,
)

data class SeasonRow(
    val id: String,
    val name: String,
    val unwatched: Int,
    /** How many episodes it holds, when the server said (#283). */
    val episodes: Int? = null,
    /** Its number, when the server said: its episodes to come are found by it (#355). */
    val number: Int? = null,
)

/** An episode to come of a series (#355), its day in words: `Today`, `Friday`, `14 January`. */
data class UpcomingEpisode(val season: Int, val number: Int, val title: String?, val day: String)

data class EpisodeRow(
    val id: String,
    val season: String,
    val seasonNumber: Int?,
    val number: Int?,
    val title: String,
    val overview: String?,
    val still: Picture?,
    val minutes: Int?,
    val progress: Float?,
    val watched: Boolean,
    val downloadable: Boolean = false,
    /** Its versions: with several, the series' page asks which one plays. */
    val versions: List<Version> = emptyList(),
    /** In the user's list (#327). */
    val favourite: Boolean = false,
)

data class SeriesPage(
    val id: String,
    val title: String,
    val year: Int?,
    val endYear: Int?,
    val rating: Float?,
    val ageRating: String?,
    val genres: List<String>,
    val overview: String?,
    val poster: Picture?,
    val backdrop: Picture?,
    val cast: List<Person>,
    val seasons: List<SeasonRow>,
    /** The episode to watch next; none when every one is watched. */
    val next: EpisodeRow?,
    /** In the user's list. */
    val favourite: Boolean = false,
    val trailer: Trailer? = null,
    /** When every episode is watched, the one Play again starts: the series' first. */
    val again: EpisodeRow? = null,
    /** The series the server suggests beside it, the page's last row (#374). */
    val similar: List<Card> = emptyList(),
    /** The title drawn as an image, when the server has one: shown in place of the title (#373). */
    val logo: Picture? = null,
)
