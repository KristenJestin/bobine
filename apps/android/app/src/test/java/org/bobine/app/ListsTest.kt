package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.bobine.app.FakeCore.Companion.RAINY
import org.bobine.app.FakeCore.Companion.RAINY_SUNDAYS
import org.bobine.app.FakeCore.Companion.WATCHLIST
import org.bobine.app.FakeCore.Companion.line
import org.bobine.core.Card
import org.bobine.core.NextEpisode
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Favorites and the playlists (#237, #294), against a fake core and invented titles. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test, but for a delay. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    private fun <T> ready(load: Load<T>?): T {
        assertTrue("not loaded: $load", load is Load.Ready)
        return (load as Load.Ready).value
    }

    /** Waits for what a delay leaves to another thread. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(10)
        }
    }

    private fun lists(marks: Marks? = null, choice: ListsChoice = MemoryListsChoice()) =
        ListsModel(core, scope, io, marks, choice).apply { load() }

    private fun keys(model: ListsModel) = model.myList(ready(model.state)).map { it.key }

    /** The cards of the part shown, in its order. */
    private fun shown(model: ListsModel) = model.cards(ready(model.state)).map { it.key }

    private fun playlists(choice: ListsChoice = MemoryListsChoice()) = PlaylistsModel(core, scope, io, choice).apply { load() }

    private fun playlistNames(model: PlaylistsModel): List<String> {
        ready(model.state)
        return model.shown.map { it.name }
    }

    @Test
    fun my_list_shows_the_favourites_the_last_added_first() {
        listOf("f2", "s1", "f3").forEach { core.setFavourite(it, true) }
        val model = lists()
        assertEquals(listOf("f3", "s1", "f2"), keys(model))
        assertFalse("the Favorites ask the playlists", "playlists" in core.asked || "lists" in core.asked)
        assertEquals("3 titles", titles(3))
        assertEquals("1 title", titles(1))
    }

    @Test
    fun all_shows_every_favourite_films_the_films_series_the_series() {
        listOf("f2", "s1", "f3").forEach { core.setFavourite(it, true) }
        assertEquals("the playlists are still a part", listOf("All", "Films", "Series", "Episodes"), ListPart.entries.map { it.label })
        val model = lists()
        assertEquals("All is not all of them", listOf("f3", "s1", "f2"), shown(model))
        model.show(ListPart.Films)
        assertEquals(listOf("f3", "f2"), shown(model))
        model.show(ListPart.Series)
        assertEquals(listOf("s1"), shown(model))
    }

    @Test
    fun a_viewer_whose_kept_part_was_playlists_finds_all() {
        val kept = context.getSharedPreferences(SharedListsChoice.NAME, Context.MODE_PRIVATE)
        // What the version before kept (#285).
        kept.edit().clear().putString("part", "Playlists").putString("playlist-sort", "Title").commit()
        val choice = SharedListsChoice(kept)
        assertEquals("the part kept is not All", ListPart.All, choice.part)
        assertEquals(ListPart.All, lists(choice = choice).part)
        assertEquals("the playlists lost their sort", ListSort.Title, choice.playlistSort)
    }

    @Test
    fun the_favourites_wear_one_name() {
        // No page, sheet or message of the phone says My list: every word shown is in the code.
        val sources = java.io.File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("no source read from ${java.io.File(".").absolutePath}", sources.isNotEmpty())
        val said = Regex("\"[^\"\n]*My list[^\"\n]*\"")
        val left = sources.flatMap { file -> said.findAll(file.readText()).map { "${file.name}: ${it.value}" }.toList() }
        assertEquals("My list is still said", emptyList<String>(), left)
        assertEquals("Favorites", Place.Lists.label)
        assertEquals("Favorites", homeSlots(null, emptyList()).single { it.key == Slots.MY_LIST }.label)
        assertEquals("Add to Favorites", favoriteAction(now = false))
        assertEquals("Remove from Favorites", favoriteAction(now = true))
        assertEquals("Films, series and episodes you add to Favorites show here.", MY_LIST_EMPTY)
        assertEquals("No film in Favorites yet.", FILMS_EMPTY)
        assertEquals("No series in Favorites yet.", SERIES_EMPTY)
        listOf(MY_LIST_HOW, FILMS_HOW, SERIES_HOW).forEach { how ->
            assertTrue("says how to add one: $how", "Add to Favorites" in how && "Press Favorite" in how)
        }
    }

    @Test
    fun the_heart_tells_and_changes_the_state() {
        assertEquals("a favourite's heart is not filled", Icons.Heart, favoriteIcon(on = true))
        assertEquals("a heart is filled when it is no favourite", Icons.HeartOutline, favoriteIcon(on = false))
        // A press changes it at once; refused, it comes back.
        core.marksFail = true
        val gate = java.util.concurrent.CountDownLatch(1).also { core.markGate = it }
        val threads = CoroutineScope(Dispatchers.Default)
        try {
            val marks = Marks(core, threads, Dispatchers.IO)
            assertTrue(marks.toggleListed("f1", listed = false))
            assertTrue("the heart waits for the server", marks.shown("f1", Mark.MyList, false))
            gate.countDown()
            waitUntil("the refusal puts the heart back") { !marks.shown("f1", Mark.MyList, false) }
        } finally {
            gate.countDown()
            core.markGate = null
            threads.cancel()
        }
    }

    @Test
    fun a_title_added_to_my_list_elsewhere_is_there_when_one_comes_back() {
        core.setFavourite("f2", true)
        val model = lists()
        assertEquals(listOf("f2"), keys(model))
        // Put in My list from a film's page, or on another device.
        core.setFavourite("f1", true)
        model.refresh()
        assertEquals("there, the last added first", listOf("f1", "f2"), keys(model))
    }

    @Test
    fun a_title_taken_out_of_my_list_from_its_poster_leaves_the_page_at_once() {
        listOf("f1", "f2").forEach { core.setFavourite(it, true) }
        val marks = Marks(core, scope, io)
        val model = lists(marks)
        marks.toggleListed("f1", listed = true)
        assertEquals(listOf("f2"), keys(model))
    }

    @Test
    fun films_and_series_show_apart() {
        listOf("f2", "s1", "f3", "s2").forEach { core.setFavourite(it, true) }
        val model = lists()
        assertEquals("All, at first", ListPart.All, model.part)
        assertEquals(listOf("s2", "f3", "s1", "f2"), shown(model))
        model.show(ListPart.Films)
        assertEquals(listOf("f3", "f2"), shown(model))
        model.show(ListPart.Series)
        assertEquals(listOf("s2", "s1"), shown(model))
        model.show(ListPart.All)
        assertEquals("both again", listOf("s2", "f3", "s1", "f2"), shown(model))
    }

    @Test
    fun the_list_is_sorted() {
        listOf("f1", "f2", "s1", "f3").forEach { core.setFavourite(it, true) }
        val model = lists()
        assertEquals(ListSort.Added, model.sorted)
        assertEquals("Last added first", model.sorted.line)
        assertEquals(listOf("f3", "s1", "f2", "f1"), shown(model))

        model.sortBy(ListSort.Title)
        assertEquals("Title, A to Z", model.sorted.line)
        // Amber Fields, Copper Sky, (The) Quiet Harbour, Tidewater.
        assertEquals(listOf("f2", "f3", "f1", "s1"), shown(model))

        model.sortBy(ListSort.Year)
        assertEquals("Newest first", model.sorted.line)
        // 2021, 2011, 1998, 1987.
        assertEquals(listOf("s1", "f2", "f1", "f3"), shown(model))
        model.show(ListPart.Films)
        assertEquals("a part keeps the sort", listOf("f2", "f1", "f3"), shown(model))
    }

    @Test
    fun titles_sort_without_their_leading_article_as_in_a_library() {
        fun card(key: String, title: String, sortTitle: String?) = Card(key, Opens.Film, key, title, null, null, null, sortTitle = sortTitle)
        val cards = listOf(
            card("f1", "The Quiet Harbour", "Quiet Harbour"),
            card("f2", "Rainy Sundays", "Rainy Sundays"),
            card("f3", "amber fields", "amber fields"),
            card("f4", "Bramble Line", null),
        )
        assertEquals(
            "the article left out, the case ignored, the title when the core gave no sort title",
            listOf("f3", "f4", "f1", "f2"),
            arranged(cards, ListPart.All, ListSort.Title).map { it.key },
        )
    }

    @Test
    fun the_choice_is_kept() {
        val kept = context.getSharedPreferences(SharedListsChoice.NAME, Context.MODE_PRIVATE)
        kept.edit().clear().commit()
        val first = lists(choice = SharedListsChoice(kept))
        playlists(SharedListsChoice(kept)).sortBy(ListSort.Title)
        first.show(ListPart.Series)
        first.sortBy(ListSort.Year)

        // The page opened again, or the app started again: a new model over what the phone keeps.
        val again = lists(choice = SharedListsChoice(context.getSharedPreferences(SharedListsChoice.NAME, Context.MODE_PRIVATE)))
        assertEquals(ListPart.Series, again.part)
        assertEquals(ListSort.Year, again.sorted)
        assertEquals("the playlists keep theirs", ListSort.Title, playlists(SharedListsChoice(kept)).sorted)
    }

    @Test
    fun an_empty_part_says_so() {
        core.setFavourite("s1", true)
        core.playlists.clear()
        val model = lists()
        model.show(ListPart.Films)
        assertTrue(shown(model).isEmpty())
        assertEquals(FILMS_EMPTY to FILMS_HOW, model.part.empty())
        model.show(ListPart.Series)
        assertEquals(SERIES_EMPTY to SERIES_HOW, model.part.empty())
        assertTrue("the playlists' page is not empty", playlistNames(playlists()).isEmpty())
        assertEquals("No playlist yet.", PLAYLISTS_EMPTY)
        assertTrue("says how to make one: $PLAYLISTS_HOW", "New playlist" in PLAYLISTS_HOW)
        model.show(ListPart.All)
        assertEquals(MY_LIST_EMPTY to MY_LIST_HOW, model.part.empty())
    }

    @Test
    fun a_title_taken_out_leaves_the_part_shown_at_once() {
        listOf("f1", "f2", "s1").forEach { core.setFavourite(it, true) }
        val marks = Marks(core, scope, io)
        val model = lists(marks)
        model.show(ListPart.Films)
        assertEquals(listOf("f2", "f1"), shown(model))
        marks.toggleListed("f1", listed = true)
        assertEquals(listOf("f2"), shown(model))
        assertEquals("the part stays", ListPart.Films, model.part)
    }

    @Test
    fun see_all_lists_every_playlist_and_keeps_its_sort() {
        val model = playlists()
        assertEquals("no year for a playlist", listOf(ListSort.Added, ListSort.Title), PLAYLIST_SORTS)
        assertEquals(ListSort.entries, ListPart.Films.sorts())
        assertEquals("Last added first", model.sorted.line)
        assertEquals(listOf("Watchlist", "Rainy Sundays"), playlistNames(model))

        model.sortBy(ListSort.Year)
        assertEquals("the year does not apply: nothing changes", ListSort.Added, model.sorted)
        model.sortBy(ListSort.Title)
        assertEquals("Title, A to Z", model.sorted.line)
        assertEquals(listOf("Rainy Sundays", "Watchlist"), playlistNames(model))
        assertTrue("the whole list was not asked", "playlists" in core.asked && "home playlists" !in core.asked)
        assertEquals("the films and series do not keep their own", ListSort.Added, lists().sorted)
    }

    @Test
    fun my_list_empty_says_how_to_fill_it() {
        val model = lists()
        assertTrue(model.myList(ready(model.state)).isEmpty())
        assertEquals(MY_LIST_EMPTY to MY_LIST_HOW, model.part.empty())
    }

    private fun playlist(undoFor: Long = PlaylistModel.UNDO_MS) =
        PlaylistModel(core, RAINY_SUNDAYS, "Rainy Sundays", scope, io, undoFor).apply { load() }

    @Test
    fun a_playlist_shows_its_titles_in_order_and_plays_one_after_the_other() {
        val model = playlist()
        assertEquals(listOf("f1", "e21", "f3"), model.lines.map { it.id })
        assertEquals("Watched", watchedLine(model.lines[0]))
        assertEquals("23% watched", watchedLine(model.lines[1]))
        assertNull(watchedLine(model.lines[2]))

        // Play all starts from the first title not finished: The Quiet Harbour was watched.
        val first = model.playAll()!!
        assertEquals("e21", first.item)
        val next = first.afterThis()
        assertEquals(NextEpisode("f3", "Copper Sky"), next)
        // The end of the last offers nothing, not the series' next episode.
        val last = first.following(next!!)
        assertEquals("f3", last.item)
        assertNull("the last title offers nothing", last.afterThis())
        assertTrue("still played through the playlist", last.playlist != null)
    }

    @Test
    fun a_playlist_played_from_its_last_title_offers_nothing_after_it() {
        val model = playlist()
        val last = playThrough(model.lines, 2)
        assertEquals("f3", last.item)
        assertNull(last.afterThis())
        // Every title watched: Play all starts again from the first.
        assertEquals(0, firstUnfinished(RAINY.map { it.copy(watched = true) }))
    }

    @Test
    fun an_episode_plays_its_series_next_episode_outside_a_playlist() {
        val request = PlayRequest("e21")
        assertNull(request.afterThis())
        val next = request.following(NextEpisode("e22", "S2 · E2 · Bell Tower", "v1"))
        assertEquals(PlayRequest("e22", "v1", next = true), next)
    }

    @Test
    fun a_title_taken_out_goes_at_once_and_comes_back_with_undo() {
        val model = playlist()
        val lowWater = model.lines[1]
        model.takeOut(lowWater)
        assertEquals("gone at once", listOf("f1", "f3"), model.lines.map { it.id })
        assertEquals(lowWater, model.taken)
        model.undo()
        assertEquals("back where it was", listOf("f1", "e21", "f3"), model.lines.map { it.id })
        assertNull(model.taken)
        Thread.sleep(50)
        assertTrue("the server was asked nothing", core.changedPlaylists.isEmpty())
    }

    @Test
    fun a_playlist_that_holds_a_film_twice_takes_out_the_line_pressed_alone() {
        // Jellyfin gives each line the title's own id: the same film twice is the same line twice.
        val harbour = line("f1")
        core.playlists[RAINY_SUNDAYS] = "Rainy Sundays" to mutableListOf(harbour, harbour.copy(), line("f3"), harbour.copy())
        val model = playlist()
        assertEquals(listOf("f1", "f1", "f3", "f1"), model.lines.map { it.id })
        model.takeOut(model.lines[1])
        assertEquals("not the line pressed alone", listOf("f1", "f3", "f1"), model.lines.map { it.id })
        model.takeOut(model.lines[2])
        assertEquals("not the last line alone", listOf("f1", "f3"), model.lines.map { it.id })
        model.undo()
        assertEquals("Undo did not bring the last back", listOf("f1", "f3", "f1"), model.lines.map { it.id })
    }

    @Test
    fun a_title_taken_out_without_undo_is_taken_out_on_the_server() {
        val model = playlist(undoFor = 30)
        model.takeOut(model.lines[1])
        waitUntil("the server is asked") { core.changedPlaylists.isNotEmpty() }
        waitUntil("the answer is shown") { (model.state as? Load.Ready)?.value?.none { it.id == "e21" } == true }
        assertEquals(listOf("remove $RAINY_SUNDAYS xe21"), core.changedPlaylists.toList())
        assertEquals(listOf("f1", "f3"), model.lines.map { it.id })
        model.refresh()
        assertEquals("the server holds it so", listOf("f1", "f3"), model.lines.map { it.id })
    }

    @Test
    fun a_playlist_one_may_not_change_says_so() {
        core.forbidden += RAINY_SUNDAYS
        val model = playlist(undoFor = 30)
        model.takeOut(model.lines[2])
        waitUntil("the server refuses") { model.said != null }
        assertEquals("You can't change this playlist.", model.said?.line)
        assertEquals("it comes back", listOf("f1", "e21", "f3"), model.lines.map { it.id })

        val picker = PlaylistPicker(core, "f2", false, scope, io).apply { load() }
        picker.pick(RAINY_SUNDAYS)
        assertEquals("You can't change this playlist.", picker.error)
        assertFalse("its check goes", picker.lines.first { it.id == RAINY_SUNDAYS }.checked)
    }

    @Test
    fun the_sheet_checks_the_playlists_that_hold_the_title_and_a_press_puts_it_in() {
        val picker = PlaylistPicker(core, "f3", false, scope, io).apply { load() }
        assertEquals(
            listOf(PickLine(RAINY_SUNDAYS, "Rainy Sundays", true), PickLine(WATCHLIST, "Watchlist", false)),
            picker.lines,
        )
        picker.pick(RAINY_SUNDAYS)
        assertTrue("a playlist that holds it asks nothing", core.changedPlaylists.isEmpty())
        picker.pick(WATCHLIST)
        assertTrue(picker.lines.first { it.id == WATCHLIST }.checked)
        assertEquals(listOf("add $WATCHLIST f3"), core.changedPlaylists.toList())
        assertNull("a film says nothing more", picker.told)
    }

    @Test
    fun a_series_added_to_a_playlist_says_how_many_episodes_went_in() {
        val picker = PlaylistPicker(core, "s1", true, scope, io).apply { load() }
        picker.pick(WATCHLIST)
        assertEquals("Added 2 episodes.", picker.told)
    }

    @Test
    fun a_new_playlist_made_from_a_title_holds_it() {
        val picker = PlaylistPicker(core, "f2", false, scope, io).apply { load() }
        assertFalse("a name of spaces makes nothing", picker.make("   "))
        assertTrue(picker.make("  Road trip "))
        assertEquals(listOf("create Road trip f2"), core.changedPlaylists.toList())
        val made = picker.lines.last()
        assertEquals("Road trip", made.name)
        assertTrue("checked", made.checked)
        assertEquals("new-1", made.id)
        assertTrue(
            "the server's playlist holds the title",
            core.playlistChoices("f2").first { it.id == "new-1" }.holds,
        )
    }
}
