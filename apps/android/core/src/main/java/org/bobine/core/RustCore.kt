package org.bobine.core

import android.content.Context
import android.os.Build
import java.io.File
import org.bobine.core.ffi.Core
import org.bobine.core.ffi.MobileException
import org.bobine.core.ffi.TokenVault
import org.bobine.core.ffi.Card as FfiCard
import org.bobine.core.ffi.EpisodeRow as FfiEpisode
import org.bobine.core.ffi.LibraryAsk as FfiLibraryAsk
import org.bobine.core.ffi.LibrarySort as FfiLibrarySort
import org.bobine.core.ffi.MediaLibrary as FfiLibrary
import org.bobine.core.ffi.LibraryKind as FfiLibraryKind
import org.bobine.core.ffi.Opens as FfiOpens
import org.bobine.core.ffi.Person as FfiPerson
import org.bobine.core.ffi.Picture as FfiPicture
import org.bobine.core.ffi.PictureKind as FfiPictureKind
import org.bobine.core.ffi.SeerrCard as FfiSeerrCard
import org.bobine.core.ffi.SeerrCheck as FfiSeerrCheck
import org.bobine.core.ffi.SeerrKind as FfiSeerrKind
import org.bobine.core.ffi.SeerrTitle as FfiSeerrTitle

/**
 * The core, over the generated bindings: the app's private folder keeps the account file (nothing
 * secret), [tokens] the token, sealed. The bindings' exceptions become [CoreException]s.
 */
class RustCore(context: Context, tokens: SealedTokens) : BobineCore, ServerPlayer {
    internal val core = refused {
        Core(context.filesDir.path, "${Build.MANUFACTURER} ${Build.MODEL}", Vault(tokens))
    }

    override fun probe(address: String) = refused { core.probe(address).let { Server(it.name, it.version) } }

    override fun signIn(address: String, user: String, password: String) =
        refused { core.signIn(address, user, password).account() }

    override fun restore() = refused { core.restore()?.account() }

    override fun whoAmI() = refused { core.whoAmI().account() }

    override fun signOut() = refused { core.signOut() }

    override fun lastAddress() = core.lastAddress()

    override fun home() = refused {
        core.home().let { home ->
            Home(
                continueWatching = home.continueWatching.map { it.card() },
                nextUp = home.nextUp.map { it.card() },
                recentlyAdded = home.recentlyAdded.map { shelf -> Shelf(shelf.library.library(), shelf.cards.map { it.card() }) },
                libraries = home.libraries.map { it.library() },
            )
        }
    }

    override fun continueWatching() = refused { core.continueWatching().map { it.card() } }

    override fun nextUp() = refused { core.nextUp().map { it.card() } }

    override fun library(library: Library, ask: LibraryAsk, start: Int, limit: Int) = refused {
        core.library(library.id, library.kind.ffi(), ask.ffi(), start.toUInt(), limit.toUInt()).let { page ->
            Posters(page.cards.map { it.card() }, page.total.toInt(), page.start.toInt())
        }
    }

    override fun libraryChoices(library: Library) = refused {
        core.libraryChoices(library.id).let { LibraryChoices(it.genres, it.decades) }
    }

    private fun LibraryAsk.ffi() = FfiLibraryAsk(
        sort = when (sort) {
            LibrarySort.Added -> FfiLibrarySort.ADDED
            LibrarySort.Title -> FfiLibrarySort.TITLE
            LibrarySort.Year -> FfiLibrarySort.YEAR
            LibrarySort.Rating -> FfiLibrarySort.RATING
        },
        unwatched = unwatched,
        genre = genre,
        decade = decade,
        letter = letter?.toString(),
    )

    private fun LibraryKind.ffi() = when (this) {
        LibraryKind.Films -> FfiLibraryKind.FILMS
        LibraryKind.Series -> FfiLibraryKind.SERIES
    }

    override fun film(id: String) = refused {
        core.film(id).run {
            FilmPage(
                id = id,
                title = title,
                year = year,
                rating = rating,
                minutes = minutes?.toInt(),
                ageRating = ageRating,
                genres = genres,
                directors = directors,
                overview = overview,
                poster = poster?.picture(),
                backdrop = backdrop?.picture(),
                progress = progress,
                watched = watched,
                versions = versions.map { Version(it.id, it.name, it.audio, it.subtitles) },
                cast = cast.map { it.person() },
                downloadable = downloadable,
                favourite = favourite,
            )
        }
    }

    override fun series(id: String) = refused {
        core.series(id).run {
            SeriesPage(
                id = id,
                title = title,
                year = year,
                endYear = endYear,
                rating = rating,
                ageRating = ageRating,
                genres = genres,
                overview = overview,
                poster = poster?.picture(),
                backdrop = backdrop?.picture(),
                cast = cast.map { it.person() },
                seasons = seasons.map { SeasonRow(it.id, it.name, it.unwatched.toInt()) },
                next = next?.episode(),
                favourite = favourite,
            )
        }
    }

    override fun episodes(series: String, season: String) = refused { core.episodes(series, season).map { it.episode() } }

    override fun search(query: String) = refused { core.search(query).map { it.card() } }

    override fun setWatched(id: String, watched: Boolean) = refused { core.setWatched(id, watched) }

    override fun setFavourite(id: String, favourite: Boolean) = refused { core.setFavourite(id, favourite) }

    override fun image(picture: Picture, width: Int) = refused {
        val kind = when (picture.kind) {
            PictureKind.Primary -> FfiPictureKind.PRIMARY
            PictureKind.Backdrop -> FfiPictureKind.BACKDROP
            PictureKind.Logo -> FfiPictureKind.LOGO
        }
        core.image(FfiPicture(picture.item, kind, picture.tag), width.toUInt())
    }

    override fun checkNewEpisodes() = refused {
        core.checkNewEpisodes().let { check ->
            EpisodesCheck(
                check.account,
                check.gained.map { NewEpisodes(it.seriesTitle, it.body, it.poster?.picture(), it.series, it.season, it.episode) },
            )
        }
    }

    override fun accountKey() = core.accountKey()

    override fun seerrSettings() = said { core.seerrSettings().let { SeerrSettings(it.address, it.keySaved) } }

    override fun saveSeerr(address: String, key: String?) = said { core.saveSeerr(address, key).check() }

    override fun testSeerr() = said { core.testSeerr().check() }

    override fun forgetSeerr() = said { core.forgetSeerr() }

    override fun seerrDiscover() = said { core.seerrDiscover().map { shelf -> SeerrShelf(shelf.heading, shelf.cards.map { it.card() }, shelf.error) } }

    override fun seerrRequests() = said { core.seerrRequests().map { SeerrRequest(it.card.card(), it.label) } }

    override fun seerrTitle(kind: SeerrKind, tmdb: Long) = said { core.seerrTitle(kind.ffi(), tmdb.toULong()).page() }

    override fun seerrRequest(kind: SeerrKind, tmdb: Long, seasons: List<Int>) =
        said { core.seerrRequest(kind.ffi(), tmdb.toULong(), seasons.map { it.toUInt() }).page() }

    override fun seerrSearch(query: String) = said { core.seerrSearch(query).map { it.card() } }

    override fun seerrImage(path: String, width: Int) = said { core.seerrImage(path, width.toUInt()) }

    /** TMDb's pictures from [address], a test's own server, instead of TMDb: the app never calls it. */
    fun seerrPicturesFrom(address: String) = core.seerrPicturesFrom(address)

    override fun play(item: String, version: String?, quality: Long?) = RustPlayer(this).play(item, version, quality)

    override fun toString() = "RustCore"

    /** The bindings' core, for the downloads over its session ([RustDownloads]). */
    internal val ffi: Core get() = core

    companion object {
        /** The core's file in the app's private folder: the device id and who is signed in. */
        const val ACCOUNT_FILE = "jellyfin.toml"

        /**
         * The app's core; refused, one that says why ([madeOrRefused]), and whose sign-in starts
         * afresh: without the account file and the sealed tokens the last start left.
         */
        fun open(context: Context, tokens: SealedTokens): BobineCore = madeOrRefused({ RustCore(context, tokens) }) {
            File(context.filesDir, ACCOUNT_FILE).delete()
            tokens.forgetAll()
        }
    }

    private fun org.bobine.core.ffi.Account.account() = Account(serverName, userName)

    private fun FfiPicture.picture() = Picture(
        item,
        when (kind) {
            FfiPictureKind.PRIMARY -> PictureKind.Primary
            FfiPictureKind.BACKDROP -> PictureKind.Backdrop
            FfiPictureKind.LOGO -> PictureKind.Logo
        },
        tag,
    )

    private fun FfiCard.card() = Card(
        key = key,
        opens = when (opens) {
            FfiOpens.FILM -> Opens.Film
            FfiOpens.SERIES -> Opens.Series
        },
        id = id,
        title = title,
        caption = caption,
        poster = poster?.picture(),
        progress = progress,
        favourite = favourite,
        watched = watched,
    )

    private fun FfiLibrary.library() = Library(
        id,
        name,
        when (kind) {
            FfiLibraryKind.FILMS -> LibraryKind.Films
            FfiLibraryKind.SERIES -> LibraryKind.Series
        },
    )

    private fun SeerrKind.ffi() = when (this) {
        SeerrKind.Movie -> FfiSeerrKind.MOVIE
        SeerrKind.Tv -> FfiSeerrKind.TV
    }

    private fun FfiSeerrKind.kind() = when (this) {
        FfiSeerrKind.MOVIE -> SeerrKind.Movie
        FfiSeerrKind.TV -> SeerrKind.Tv
    }

    private fun FfiSeerrCheck.check() = SeerrCheck(line, ownerLine)

    private fun FfiSeerrCard.card() = SeerrCard(kind.kind(), tmdb.toLong(), title, caption, poster, status, inLibrary)

    private fun FfiSeerrTitle.page() = SeerrTitle(
        kind = kind.kind(),
        tmdb = tmdb.toLong(),
        title = title,
        facts = facts,
        rating = rating,
        overview = overview,
        genres = genres,
        poster = poster,
        backdrop = backdrop,
        cast = cast.map { SeerrPerson(it.name, it.character, it.photo) },
        status = status,
        inLibrary = inLibrary,
        canRequest = canRequest,
        seasons = seasons.map { SeerrSeason(it.number.toInt(), it.name, it.episodes.toInt()) },
    )

    /** A call to Seerr: as [refused], and Seerr out of reach said in the desktop's words. */
    private fun <T> said(call: () -> T): T = try {
        refused(call)
    } catch (error: MobileException.Unreachable) {
        throw CoreException(error.why, unreachable = true)
    }

    private fun FfiPerson.person() = Person(id, name, role, photo?.picture())

    private fun FfiEpisode.episode() = EpisodeRow(
        id = id,
        season = season,
        seasonNumber = seasonNumber?.toInt(),
        number = number?.toInt(),
        title = title,
        overview = overview,
        still = still?.picture(),
        minutes = minutes?.toInt(),
        progress = progress,
        watched = watched,
        downloadable = downloadable,
        versions = versions.map { Version(it.id, it.name, it.audio, it.subtitles) },
    )

    private fun <T> refused(call: () -> T): T = try {
        call()
    } catch (error: MobileException.SignedOut) {
        throw CoreException(error.why, signedOut = true)
    } catch (error: MobileException.Refused) {
        throw CoreException(error.why)
    }

    /** The core's vault, over the sealed tokens: whatever the Keystore throws is a refusal said. */
    private class Vault(private val tokens: SealedTokens) : TokenVault {
        override fun keep(account: String, token: ByteArray) = said { tokens.keep(account, token) }

        override fun read(account: String) = said { tokens.read(account) }

        override fun forget(account: String) = said { tokens.forget(account) }

        private fun <T> said(call: () -> T): T = try {
            call()
        } catch (error: Exception) {
            throw MobileException.Refused("the phone's keystore refused: ${error.javaClass.simpleName}")
        }
    }
}

/**
 * The core [make] gives, or, when it is refused (an account file it cannot read, a folder it cannot
 * write), a [RefusedCore] that says why instead of crashing the app at every start.
 */
fun madeOrRefused(make: () -> BobineCore, afresh: () -> Unit): BobineCore = try {
    make()
} catch (refused: CoreException) {
    RefusedCore(refused.message ?: "The app's data cannot be read.") {
        afresh()
        make()
    }
}

/**
 * A core that could not be made. The start asks for the last session and is told [why], which the
 * sign-in shows; probing a server or signing in starts afresh ([afresh] forgets what the last start
 * left and makes the core again) and goes on with that core.
 */
class RefusedCore(private val why: String, private val afresh: () -> BobineCore) : BobineCore, ServerPlayer {
    @Volatile
    private var core: BobineCore? = null

    @Synchronized
    private fun started(): BobineCore = core ?: afresh().also { core = it }

    /** The core its sign-in made afresh, which the downloads go on with; none before. */
    val madeAfresh: BobineCore?
        get() = core

    override fun probe(address: String) = started().probe(address)

    override fun signIn(address: String, user: String, password: String) = started().signIn(address, user, password)

    override fun restore(): Account? = (core ?: throw CoreException(why)).restore()

    /** The core made afresh by a sign-in; none yet, no one is signed in. */
    private fun signedIn() = core ?: throw CoreException("no one is signed in", signedOut = true)

    override fun whoAmI() = signedIn().whoAmI()

    override fun signOut() {
        core?.signOut()
    }

    override fun lastAddress() = core?.lastAddress()

    override fun home() = signedIn().home()

    override fun continueWatching() = signedIn().continueWatching()

    override fun nextUp() = signedIn().nextUp()

    override fun library(library: Library, ask: LibraryAsk, start: Int, limit: Int) = signedIn().library(library, ask, start, limit)

    override fun libraryChoices(library: Library) = signedIn().libraryChoices(library)

    override fun film(id: String) = signedIn().film(id)

    override fun series(id: String) = signedIn().series(id)

    override fun episodes(series: String, season: String) = signedIn().episodes(series, season)

    override fun search(query: String) = signedIn().search(query)

    override fun setWatched(id: String, watched: Boolean) = signedIn().setWatched(id, watched)

    override fun setFavourite(id: String, favourite: Boolean) = signedIn().setFavourite(id, favourite)

    override fun image(picture: Picture, width: Int) = signedIn().image(picture, width)

    override fun checkNewEpisodes() = signedIn().checkNewEpisodes()

    override fun accountKey() = core?.accountKey()

    override fun seerrSettings() = signedIn().seerrSettings()

    override fun saveSeerr(address: String, key: String?) = signedIn().saveSeerr(address, key)

    override fun testSeerr() = signedIn().testSeerr()

    override fun forgetSeerr() = signedIn().forgetSeerr()

    override fun seerrDiscover() = signedIn().seerrDiscover()

    override fun seerrRequests() = signedIn().seerrRequests()

    override fun seerrTitle(kind: SeerrKind, tmdb: Long) = signedIn().seerrTitle(kind, tmdb)

    override fun seerrRequest(kind: SeerrKind, tmdb: Long, seasons: List<Int>) = signedIn().seerrRequest(kind, tmdb, seasons)

    override fun seerrSearch(query: String) = signedIn().seerrSearch(query)

    override fun seerrImage(path: String, width: Int) = signedIn().seerrImage(path, width)

    override fun play(item: String, version: String?, quality: Long?) = (signedIn() as ServerPlayer).play(item, version, quality)

    override fun toString() = "RefusedCore"
}
