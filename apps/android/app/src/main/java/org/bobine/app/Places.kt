package org.bobine.app

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** A place of the bottom bar (#238), and the page it opens on. The Downloads are a page of the Home's (#294). */
enum class Place(val first: Page, val label: String) {
    Home(Page.Home, "Home"),
    Search(Page.Search, "Search"),
    Lists(Page.Lists, "Favorites"),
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

    /** Raised by each tap on Search in the bar: its field takes the keyboard (#300). */
    var searches by mutableIntStateOf(0)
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
        if (place == Place.Search) searches++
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
        current = Place.Home
        val pages = stack(Place.Home)
        if (pageOf(pages.entries.last()) != Page.Downloads) pages.push(make())
    }

    /** The server answers again after it was asked: the Home, without the Downloads opened for want of it. */
    fun backOnline() {
        current = Place.Home
        val pages = stacks[Place.Home] ?: return
        if (pages.entries.size > 1 && pageOf(pages.entries.last()) == Page.Downloads) pages.back()
    }

    /** Whether the page shown needs the server, with none: all but the Downloads. */
    fun unreachable(offline: Boolean): Boolean = offline && pageOf(stack().entries.last()) != Page.Downloads

    /** Back: the page under this one, else the Home. */
    fun back() {
        val pages = stacks[current]
        if (pages != null && pages.entries.size > 1) pages.back() else current = Place.Home
    }
}

/**
 * Whether the server answering again takes the app to the Home: only when it was [asked] (the start
 * still waited for it, or Try again was pressed) while the app [showedDownloads] for want of it.
 * Back by itself, or at a start that showed the Home kept (#324), the place shown stays.
 */
internal fun homeOnReturn(asked: Boolean, showedDownloads: Boolean, offline: Boolean): Boolean = asked && showedDownloads && !offline

/**
 * Whether the downloads open over the Home: when the start, which showed the Home kept while it
 * asked (#324), learns the server does not answer.
 */
internal fun downloadsOnLoss(wasOffline: Boolean, offline: Boolean): Boolean = offline && !wasOffline

/** The places as the saved state keeps them: the current one, and each one's pages. */
internal class KeptPlaces(val current: Place, val pages: Map<Place, List<Kept>>)

internal fun savedPlaces(current: Place, pages: Map<Place, List<Kept>>): Bundle = Bundle().apply {
    putString("current", current.name)
    pages.forEach { (place, kept) -> putBundle("place:${place.name}", saved(kept)) }
}

/**
 * The places [savedPlaces] kept; none when nothing was kept. A place's pages always start on its own.
 * Kept by a version where the Downloads were a place of their own (#238), they show over the Home's pages.
 */
internal fun placesOf(saved: Bundle?): KeptPlaces? {
    val name = saved?.getString("current") ?: return null
    val pages = Place.entries.mapNotNull { place ->
        val kept = pagesOf(saved.getBundle("place:${place.name}"))
        if (kept.firstOrNull()?.page == place.first) place to kept else null
    }.toMap()
    if (name == "Downloads") {
        val home = pages[Place.Home] ?: listOf(Kept(Page.Home))
        return KeptPlaces(Place.Home, pages + (Place.Home to home + Kept(Page.Downloads)))
    }
    return KeptPlaces(Place.entries.firstOrNull { it.name == name } ?: Place.Home, pages)
}
