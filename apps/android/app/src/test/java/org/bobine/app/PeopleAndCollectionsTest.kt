package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.LibraryKind
import org.bobine.core.Picture
import org.bobine.core.PictureKind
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

/** People, genres and collections (#240): what their pages show, against a fake core with invented data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PeopleAndCollectionsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test. */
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

    private fun waitFor(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < until) Thread.sleep(10)
    }

    @Test
    fun a_tap_on_a_face_opens_the_persons_page_with_their_films_and_series() {
        val film = FilmModel(core, "f1", scope, io).apply { load() }
        val face = ready(film.state).cast.first()
        val page = face.page()
        assertEquals("a face opens its person's page, with the face's name", Page.Person("p2", "Tomas Brell", null), page)

        val person = PersonModel(core, (page as Page.Person).id, scope, io).apply { load() }
        val titles = ready(person.state)
        assertEquals("their films, the newest first", listOf("Northbound", "The Quiet Harbour"), titles.films.map { it.title })
        assertEquals("then their series", listOf("Tidewater"), titles.series.map { it.title })
        assertTrue("the person's titles were not asked", "person p2" in core.asked)
    }

    @Test
    fun a_film_of_a_collection_shows_its_other_films_by_year() {
        val model = FilmModel(core, "f1", scope, io).apply { load() }
        val row = model.collection
        assertEquals("Harbour Trilogy", row?.name)
        assertEquals("its other films, by year", listOf("Return to the Harbour", "Harbour Lights"), row?.films?.map { it.title })
    }

    @Test
    fun a_film_in_no_collection_shows_no_such_row() {
        val model = FilmModel(core, "f2", scope, io).apply { load() }
        ready(model.state)
        assertTrue("the collection was not asked", "collection of f2" in core.asked)
        assertNull(model.collection)
    }

    @Test
    fun a_failed_collection_lookup_leaves_the_page_as_it_is() {
        core.collectionFails = true
        val model = FilmModel(core, "f1", scope, io).apply { load() }
        assertEquals("the page shows, whatever the lookup", "The Quiet Harbour", ready(model.state).title)
        assertTrue("the collection was not asked", "collection of f1" in core.asked)
        assertNull("a failed lookup shows a row", model.collection)
    }

    @Test
    fun a_films_page_never_waits_for_its_collection() {
        val gate = CountDownLatch(1)
        core.collectionGate = gate
        val model = FilmModel(core, "f1", CoroutineScope(Dispatchers.IO), Dispatchers.IO).apply { load() }
        waitFor { model.state is Load.Ready }
        assertEquals("the page waits for its collection", "The Quiet Harbour", ready(model.state).title)
        assertNull(model.collection)
        gate.countDown()
        waitFor { model.collection != null }
        assertEquals("the row never came after the page", "Harbour Trilogy", model.collection?.name)
    }

    @Test
    fun the_collections_grid_shows_each_with_a_poster() {
        val model = CollectionsModel(core, scope, io).apply { load() }
        val cards = ready(model.state)
        assertEquals(listOf("Harbour Trilogy", "Lone Wolves", "Paper Moons"), cards.map { it.name })
        assertEquals("its own picture", Picture("c1", PictureKind.Primary, "poster-c1"), model.poster(cards[0]))
        assertEquals("else its first film's", Picture("f9", PictureKind.Primary, "poster-9"), model.poster(cards[1]))
        assertNull("none at all: its initial", model.poster(cards[2]))
        assertFalse("a collection with its own poster asked for another", "collection poster c1" in core.asked)
        assertEquals("3 films", films(cards[0].films!!))
        assertEquals("1 film", films(1))
    }

    @Test
    fun a_collections_page_shows_its_films_by_year() {
        val page = ready(CollectionModel(core, "c1", scope, io).apply { load() }.state)
        assertEquals("Harbour Trilogy", page.name)
        assertEquals(listOf("The Quiet Harbour", "Return to the Harbour", "Harbour Lights"), page.films.map { it.title })
    }

    @Test
    fun a_poster_marked_then_unmarked_elsewhere_shows_what_the_server_says() {
        val marks = Marks(core, scope, io)
        // Marked here, then unmarked on another device: the pages read after it have the last word.
        assertTrue(marks.toggleWatched("f8", listed = false))
        assertTrue(marks.toggleWatched("f7", listed = false))
        core.watchedNow["f8"] = false
        core.watchedNow["f7"] = false

        val person = ready(PersonModel(core, "p2", scope, io, marks).apply { load() }.state)
        assertFalse("the person's page shows a mark the server no longer has", marks.watched(person.films.first { it.key == "f8" }))

        val film = FilmModel(core, "f1", scope, io, marks).apply { load() }
        val row = film.collection?.films.orEmpty()
        assertFalse("the collection's row shows a mark the server no longer has", marks.watched(row.first { it.key == "f7" }))

        assertTrue(marks.toggleWatched("f6", listed = false))
        core.watchedNow["f6"] = false
        val page = ready(CollectionModel(core, "c1", scope, io, marks).apply { load() }.state)
        assertFalse("the collection's page shows a mark the server no longer has", marks.watched(page.films.first { it.key == "f6" }))
    }

    @Test
    fun a_genre_opens_the_library_filtered_on_it() {
        val libraries = listOf(FakeCore.FILMS, FakeCore.SERIES)
        val page = genrePage(libraries, LibraryKind.Films, "Drama")
        assertEquals("a film's genre opens the films' library on it", Page.Shelf(FakeCore.FILMS, genre = "Drama"), page)
        assertEquals(Page.Shelf(FakeCore.SERIES, genre = "Drama"), genrePage(libraries, LibraryKind.Series, "Drama"))
        assertNull("no library of that kind: no grid", genrePage(listOf(FakeCore.SERIES), LibraryKind.Films, "Drama"))

        LibraryModel(core, FakeCore.FILMS, scope, io, LibraryAsks.opening(page!!)).need(0)
        assertTrue("the grid is not asked on that genre: ${core.asked}", "library 0 Drama" in core.asked)
    }

    @Test
    fun the_pages_survive_the_app_being_closed_by_the_system() {
        val pages = listOf(
            Page.Home,
            Page.Film("f1"),
            Page.Person("p2", "Tomas Brell", Picture("p2", PictureKind.Primary, "photo-tb")),
            Page.Person("p1", "Ines Varga"),
            Page.Collections,
            Page.Collection("c1", "Harbour Trilogy"),
            Page.Shelf(FakeCore.FILMS, genre = "Drama"),
        )
        assertEquals("ids and titles, read back", pages, pagesOf(saved(pages.map { Kept(it) })).map { it.page })
    }
}
