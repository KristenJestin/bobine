package org.bobine.app

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.bobine.app.FakeCore.Companion.LOW_WATER
import org.bobine.app.FakeCore.Companion.QUIET_HARBOUR
import org.bobine.app.FakeCore.Companion.SEASON_2
import org.bobine.core.EpisodeRow
import org.bobine.core.Home
import org.bobine.core.PlaylistLine
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A favourite's heart on its picture, and an episode as a favourite (#327), against a fake core and invented titles. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeartsTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    /** Inline: each call finishes before the next line of the test. */
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val io = Dispatchers.Unconfined

    /** The server's thread, for a request kept on its way by [FakeCore.markGate]. */
    private val server = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    @After
    fun stop() = server.close()

    private fun <T> ready(load: Load<T>?): T {
        assertTrue("not loaded: $load", load is Load.Ready)
        return (load as Load.Ready).value
    }

    /** Waits for the server's answer, set from its thread. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < until) { "never: $what" }
            Thread.sleep(10)
        }
    }

    private val bellTower = EpisodeRow("e22", SEASON_2, 2, 2, "Bell Tower", null, null, 48, null, false)

    private fun line(favourite: Boolean?) = PlaylistLine("x1", "f1", Opens.Film, "f1", null, "The Quiet Harbour", "1998", null, null, false, favourite)

    @Test
    fun a_favourite_shows_its_heart() {
        val marks = Marks(core, scope, io)
        assertTrue("a favourite has no heart", marks.favourite(QUIET_HARBOUR.copy(favourite = true)))
        assertFalse("a title not in the Favorites has one", marks.favourite(QUIET_HARBOUR.copy(favourite = false)))
        assertFalse("a card whose list does not say has one", marks.favourite(QUIET_HARBOUR.copy(favourite = null)))
        assertTrue("without the marks, the list's word", (null as Marks?).favourite(QUIET_HARBOUR.copy(favourite = true)))
        assertTrue("an episode of the series' page", marks.favourite(bellTower.copy(favourite = true)))
        assertFalse(marks.favourite(bellTower))
        assertTrue("a playlist's line", marks.favourite(line(favourite = true)))
        assertFalse(marks.favourite(line(favourite = null)))
    }

    @Test
    fun the_favorites_page_shows_none() {
        val home = Home(emptyList(), emptyList(), emptyList(), emptyList())
        val rows = homeRows(home, myList = listOf(QUIET_HARBOUR.copy(favourite = true)))
        val favourites = rows.single { it.key == Slots.MY_LIST }
        assertFalse("the Favorites' row shows hearts", favourites.hearts)
        assertFalse("the Favorites' page shows hearts", FAVORITES_HEARTS)
        val started = homeRows(Home(listOf(QUIET_HARBOUR.copy(favourite = true)), emptyList(), emptyList(), emptyList()))
        assertTrue("another row shows none", started.single().hearts)
    }

    @Test
    fun an_episodes_card_shows_the_episodes_mark() {
        val marks = Marks(core, scope, io)
        val episode = LOW_WATER.copy(favourite = true)
        assertTrue(marks.favourite(episode))
        // Its series taken out: the episode is still one.
        marks.toggleListed(episode.id, listed = true)
        assertTrue("the series' press took the episode's heart", marks.favourite(episode))
        assertFalse("the series' card kept its heart", marks.favourite(episode.copy(key = episode.id)))
        // The episode taken out: its own heart goes.
        marks.toggleListed(episode.key, listed = true)
        assertFalse(marks.favourite(episode))
        assertEquals(listOf("favourite s1 false", "favourite e21 false"), core.marked.toList())
    }

    @Test
    fun a_heart_comes_and_goes_at_once() {
        val gate = CountDownLatch(1).also { core.markGate = it }
        val marks = Marks(core, scope, server)
        val card = QUIET_HARBOUR.copy(favourite = false)
        assertTrue(marks.toggleListed(card.key, card.favourite == true))
        assertTrue("the heart waits for the server", marks.favourite(card))
        gate.countDown()
        waitUntil("the server answers") { !marks.pending(card.key, Mark.MyList) }
        assertTrue(marks.favourite(card))

        // Refused: it comes back as it was.
        core.marksFail = true
        core.markGate = null
        val refused = Marks(core, scope, io)
        refused.toggleListed(card.key, listed = false)
        assertFalse("the heart stays though the server refused", refused.favourite(card))
        assertEquals(Marks.FAILED, refused.said?.line)
    }

    @Test
    fun the_episodes_have_their_part() {
        assertEquals(listOf("All", "Films", "Series", "Episodes"), ListPart.entries.map { it.label })
        listOf("f2", "e21", "s1").forEach { core.setFavourite(it, true) }
        val model = ListsModel(core, scope, io).apply { load() }
        fun shown() = model.cards(ready(model.state)).map { it.key }
        assertEquals("All holds the three", listOf("s1", "e21", "f2"), shown())
        model.show(ListPart.Series)
        assertEquals("an episode among the series", listOf("s1"), shown())
        model.show(ListPart.Films)
        assertEquals(listOf("f2"), shown())
        model.show(ListPart.Episodes)
        assertEquals(listOf("e21"), shown())
        // The sort works for the part.
        model.sortBy(ListSort.Title)
        assertEquals(listOf("e21"), shown())

        // A press opens its series on its season.
        val episode = ready(model.state).single { it.key == "e21" }
        assertEquals(Page.Series("s1", season = SEASON_2), episode.favoritePage())
        assertEquals(Page.Film("f2"), ready(model.state).single { it.key == "f2" }.favoritePage())

        // Empty, the part says so and how to fill it, in the words of the others.
        assertEquals("No episode in Favorites yet." to "Long-press an episode and choose Add to Favorites.", ListPart.Episodes.empty())
        assertEquals("Films, series and episodes you add to Favorites show here.", MY_LIST_EMPTY)
        // The Home's row holds the episodes too, the last added first, and opens them as the page does.
        assertEquals(listOf("s1", "e21", "f2"), core.myList().map { it.key })
        val row = homeRows(Home(emptyList(), emptyList(), emptyList(), emptyList()), myList = core.myList()).single { it.key == Slots.MY_LIST }
        assertEquals(Page.Series("s1", season = SEASON_2), row.page(row.cards.single { it.key == "e21" }))
        val started = homeRows(Home(listOf(LOW_WATER), emptyList(), emptyList(), emptyList())).single()
        assertEquals("Continue watching no longer opens on the next episode", LOW_WATER.page(), started.page(LOW_WATER))
    }
}
