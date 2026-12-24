package org.bobine.app

import android.content.SharedPreferences
import org.bobine.core.Library

// The order of the Home's rows (#284): the viewer moves them and hides them, and the phone keeps
// that per account. A row is kept by a name that stays, never by its place or its heading: a
// library by its id.

/** The names of the Home's rows that are not a library's. */
object Slots {
    const val FEATURED = "featured"
    const val CONTINUE_WATCHING = "continue-watching"
    const val NEXT_UP = "next-up"
    /** The Favorites (#294): the name stays My list's, so that an order chosen before keeps them. */
    const val MY_LIST = "my-list"
    const val PLAYLISTS = "playlists"
    /** The watchlist's tile (#338): only while a watchlist is chosen. */
    const val WATCHLIST = "watchlist"

    /** What a library gained lately. */
    fun library(id: String) = "library:$id"
}

/** What the viewer chose: the rows' names in order, and those hidden. */
data class HomeLayout(val order: List<String>, val hidden: Set<String>)

/** A row as Edit Home lists it: its name, its heading, whether the Home shows it. */
data class Slot(val key: String, val label: String, val shown: Boolean)

/**
 * The rows of a Home whose server has [libraries], in the order [kept] says (null: never chosen,
 * the featured picture hidden). A library [kept] does not know comes at the end, shown; one that
 * left the server is left out. The playlists (#294) come last at first, and at the end of an order
 * chosen before them. The [watchlist]'s tile (#338), while one is chosen, comes under Continue
 * watching until the viewer moves it.
 */
fun homeSlots(kept: HomeLayout?, libraries: List<Library>, watchlist: Boolean = false): List<Slot> {
    val known = linkedMapOf(
        Slots.FEATURED to "Featured picture",
        Slots.CONTINUE_WATCHING to "Continue watching",
        Slots.NEXT_UP to "Next up",
        Slots.MY_LIST to "Favorites",
    )
    libraries.forEach { known[Slots.library(it.id)] = "Recently added in ${it.name}" }
    known[Slots.PLAYLISTS] = "Playlists"
    if (watchlist) known[Slots.WATCHLIST] = "Watchlist"
    val layout = kept ?: HomeLayout(emptyList(), setOf(Slots.FEATURED))
    val placed = layout.order.filter { it in known }.distinct()
    val order = (placed + known.keys.filterNot { it in layout.order || it == Slots.WATCHLIST }).let { order ->
        when {
            !watchlist || Slots.WATCHLIST in placed -> order
            else -> order.indexOf(Slots.CONTINUE_WATCHING).let { at -> order.take(at + 1) + Slots.WATCHLIST + order.drop(at + 1) }
        }
    }
    return order.map { Slot(it, known.getValue(it), it !in layout.hidden) }
}

/** What to keep of these rows: the names of those left out are forgotten. */
fun List<Slot>.layout(): HomeLayout = HomeLayout(map { it.key }, filterNot { it.shown }.map { it.key }.toSet())

/** These rows, [key] put at [to] (kept within them). */
fun List<Slot>.moved(key: String, to: Int): List<Slot> {
    val from = indexOfFirst { it.key == key }
    if (from < 0) return this
    return toMutableList().apply { add(to.coerceIn(0, size - 1), removeAt(from)) }
}

/** Where the phone keeps each account's [HomeLayout]: nothing secret, only the rows' names. */
interface HomeLayouts {
    /** What [account] chose; null when it never did. */
    fun read(account: String): HomeLayout?

    fun keep(account: String, layout: HomeLayout)
}

/** Kept for this run only: the tests, and a Home with nothing to keep. */
class MemoryHomeLayouts : HomeLayouts {
    private val kept = mutableMapOf<String, HomeLayout>()

    override fun read(account: String): HomeLayout? = synchronized(kept) { kept[account] }

    override fun keep(account: String, layout: HomeLayout) = synchronized(kept) { kept[account] = layout }
}

/** Kept in the app's preferences `home`, under the account's key (`<server id>/<user id>`). */
class SharedHomeLayouts(private val preferences: SharedPreferences) : HomeLayouts {
    override fun read(account: String): HomeLayout? {
        val order = preferences.getString("$account $ORDER", null) ?: return null
        val hidden = preferences.getString("$account $HIDDEN", null).orEmpty()
        return HomeLayout(order.lines().filter { it.isNotEmpty() }, hidden.lines().filter { it.isNotEmpty() }.toSet())
    }

    override fun keep(account: String, layout: HomeLayout) {
        preferences.edit()
            .putString("$account $ORDER", layout.order.joinToString("\n"))
            .putString("$account $HIDDEN", layout.hidden.joinToString("\n"))
            .apply()
    }

    companion object {
        /** The preferences that hold them. */
        const val NAME = "home"
        private const val ORDER = "order"
        private const val HIDDEN = "hidden"
    }
}
