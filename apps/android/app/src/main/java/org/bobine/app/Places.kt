package org.bobine.app

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A place of the bottom bar (#238), and the page it opens on. */
enum class Place(val first: Page, val label: String) {
    Home(Page.Home, "Home"),
    Search(Page.Search, "Search"),
    Lists(Page.Lists, "My list"),
    Downloads(Page.Downloads, "Downloads"),
}

/**
 * The browser's places, each with its own pages ([BackStack]): going to another place keeps where
 * this one was. A place's pages are made the first time it shows ([opening]), so a place never
 * visited asks nothing of the server.
 */
class Places<T>(start: Place = Place.Home, private val pageOf: (T) -> Page, private val opening: (Place) -> BackStack<T>) {
    var current by mutableStateOf(start)
        private set

    /** Raised by a tap on the current place already at its first page: that page goes back to its top. */
    var tops by mutableIntStateOf(0)
        private set

    private val stacks = mutableMapOf<Place, BackStack<T>>()

    /** The pages of [place], made the first time it is asked. */
    fun stack(place: Place = current): BackStack<T> = stacks.getOrPut(place) { opening(place) }

    /** The pages of [place] when it was shown already; none otherwise. */
    fun opened(place: Place): BackStack<T>? = stacks[place]

    /** Every place shown so far, with its pages: what the saved state keeps. */
    fun opened(): Map<Place, List<T>> = stacks.mapValues { it.value.entries }

    /** Goes to [place], as it was left. */
    fun go(place: Place) {
        current = place
    }

    /** A tap in the bar: another place shows as it was left; the current one goes back to its first page, then to its top. */
    fun tap(place: Place) {
        if (place != current) {
            current = place
            return
        }
        val pages = stacks[place] ?: return
        if (pages.entries.size > 1) pages.toFirst() else tops++
    }

    /**
     * Whether Back stays in the app: a page over a place's first, or a place other than the Home.
     * It makes no pages: a place not shown yet (the Home saying the server cannot be reached)
     * must not ask the server for them. Read it once the place's pages showed.
     */
    val canGoBack: Boolean get() = current != Place.Home || (stacks[current]?.entries?.size ?: 1) > 1

    /** The Downloads (#294), a page over the Home's: from the menu, a notification, or a start with no server. */
    fun openDownloads(make: () -> T) {
        current = Place.Downloads
    }

    /** The server answers again after it was asked: the Home. */
    fun backOnline() {
        current = Place.Home
    }

    /** Whether the page shown needs the server, with none. */
    fun unreachable(offline: Boolean): Boolean = offline && current != Place.Downloads

    /** Back: the page under this one, else the Home. */
    fun back() {
        val pages = stacks[current]
        if (pages != null && pages.entries.size > 1) pages.back() else current = Place.Home
    }
}

/** Where the browser opens: the Downloads with no server; else where the system left it ([kept]), or the Home. */
internal fun startingPlace(offline: Boolean, kept: Place?): Place = if (offline) Place.Downloads else kept ?: Place.Home

/**
 * Whether the server answering again takes the app to the Home: only when it was [asked] (the start
 * still waited for it, or Try again was pressed). Back by itself, the place shown stays.
 */
internal fun homeOnReturn(asked: Boolean, offline: Boolean): Boolean = asked && !offline

/** The places as the saved state keeps them: the current one, and each one's pages. */
internal class KeptPlaces(val current: Place, val pages: Map<Place, List<Kept>>)

internal fun savedPlaces(current: Place, pages: Map<Place, List<Kept>>): Bundle = Bundle().apply {
    putString("current", current.name)
    pages.forEach { (place, kept) -> putBundle("place:${place.name}", saved(kept)) }
}

/** The places [savedPlaces] kept; none when nothing was kept. A place's pages always start on its own. */
internal fun placesOf(saved: Bundle?): KeptPlaces? {
    val current = saved?.getString("current")?.let { name -> Place.entries.firstOrNull { it.name == name } } ?: return null
    val pages = Place.entries.mapNotNull { place ->
        val kept = pagesOf(saved.getBundle("place:${place.name}"))
        if (kept.firstOrNull()?.page == place.first) place to kept else null
    }.toMap()
    return KeptPlaces(current, pages)
}
