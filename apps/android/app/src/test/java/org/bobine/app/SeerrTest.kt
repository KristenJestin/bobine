package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.SealedTokens
import org.bobine.core.SeerrKind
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

/**
 * Seerr on the phone (#246), against the fake core: its Settings card, Discover and the Home's pill,
 * a title's page and its request, the search's last section. The key is typed once, and never
 * comes back to the screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeerrTest {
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

    /** Seerr saved from its Settings card, with the right key. */
    private fun configured(): SeerrSettingsModel = SeerrSettingsModel(core, scope, io).apply {
        load()
        address = "https://seerr.invalid"
        key = FakeCore.SEERR_KEY
        save()
    }

    @Test
    fun not_configured_nothing_of_seerr_shows() {
        val home = HomeModel(core, scope, io).apply { load() }
        assertFalse("the Home offers Discover", home.discover)
        val search = SearchModel(core, scope, io, pause = 0).apply { type("harbour") }
        assertEquals("the search's last section", emptyList<Any>(), search.elsewhere)
    }

    @Test
    fun once_configured_the_home_s_pills_open_discover() {
        configured()
        val home = HomeModel(core, scope, io).apply { load() }
        assertTrue("the Home offers no Discover", home.discover)
        val discover = DiscoverModel(core, scope, io).apply { load() }
        assertEquals(listOf("Trending", "Popular movies", "Popular series", "Upcoming"), ready(discover.rows).map { it.heading })
        val trending = ready(discover.rows).first().cards
        assertEquals("Harbour Nights", trending[1].title)
        assertNull("nobody asked for it", trending[1].status)
        assertEquals("Pending", trending[2].status)
        assertEquals("my requests end Discover", emptyList<Any>(), ready(discover.mine))
    }

    @Test
    fun a_wrong_key_says_so_and_is_not_kept() {
        val model = SeerrSettingsModel(core, scope, io)
        model.address = "https://seerr.invalid"
        model.key = "not-the-key"
        model.save()
        assertEquals("Seerr refused the API key.", model.said)
        assertTrue("said as a failure", model.failed)
        assertFalse("the wrong key was kept", model.keySaved)
        assertFalse(core.seerrSettings().configured)
        assertFalse("the Home offers Discover", HomeModel(core, scope, io).apply { load() }.discover)
    }

    @Test
    fun the_key_is_typed_once_and_never_comes_back() {
        val model = configured()
        assertEquals("Connected to Seerr 2.7.3.", model.said)
        assertFalse(model.failed)
        assertEquals("the field still holds the key", "", model.key)
        assertTrue("the field does not say a key is saved", model.keySaved)
        val again = SeerrSettingsModel(core, scope, io).apply { load() }
        assertEquals("https://seerr.invalid", again.address)
        assertEquals("the key came back", "", again.key)
        assertTrue(again.keySaved)
        // Saved again without a key typed: the one kept goes on.
        again.address = "https://requests.invalid"
        again.save()
        assertEquals("Connected to Seerr 2.7.3.", again.said)
        assertEquals("https://requests.invalid", core.seerrSettings().address)
    }

    @Test
    fun both_fields_emptied_forget_seerr() {
        val model = configured()
        model.address = ""
        model.save()
        assertFalse(model.keySaved)
        assertFalse(core.seerrSettings().configured)
    }

    @Test
    fun a_film_asked_for_shows_as_asked_at_once() {
        configured()
        val page = RequestModel(core, SeerrKind.Movie, FakeCore.HARBOUR_NIGHTS, scope, io).apply { load() }
        assertTrue(ready(page.state).canRequest)
        assertEquals("Request", page.button)
        page.request()
        assertEquals(listOf("movie 9003"), core.seerrAsked)
        assertEquals("Pending", ready(page.state).status)
        assertFalse("it can be asked for again", ready(page.state).canRequest)
        page.request()
        assertEquals("a second press asks again", listOf("movie 9003"), core.seerrAsked)
    }

    @Test
    fun a_series_is_asked_for_by_season() {
        configured()
        val page = RequestModel(core, SeerrKind.Tv, FakeCore.COPPER_COAST, scope, io).apply { load() }
        assertEquals("every season is checked at first", setOf(1, 2, 3), page.chosen)
        assertEquals("Request 3 seasons", page.button)
        page.toggle(2)
        assertEquals("Request 2 seasons", page.button)
        page.toggle(3)
        assertEquals("Request season 1", page.button)
        page.toggle(1)
        assertEquals("Choose a season", page.button)
        page.request()
        assertEquals("nothing is asked without a season", emptyList<String>(), core.seerrAsked)
        page.toggle(1)
        page.toggle(3)
        page.request()
        assertEquals(listOf("tv 7002 [1, 3]"), core.seerrAsked)
        assertEquals("the seasons asked for are offered again", listOf(2), ready(page.state).seasons.map { it.number })
        assertEquals(setOf(2), page.chosen)
    }

    @Test
    fun a_title_already_on_the_server_opens_its_page() {
        configured()
        val held = ready(DiscoverModel(core, scope, io).apply { load() }.rows).first().cards.first()
        assertEquals("In library", held.status)
        assertEquals("its card opens the library's page", Page.Film("f1"), held.page())
        val missing = ready(DiscoverModel(core, scope, io).apply { load() }.rows).first().cards[1]
        assertEquals(Page.Request(SeerrKind.Movie, FakeCore.HARBOUR_NIGHTS, "Harbour Nights"), missing.page())
        val page = RequestModel(core, SeerrKind.Movie, FakeCore.QUIET_HARBOUR_TMDB, scope, io).apply { load() }
        assertEquals("its page leads to the library", Page.Film("f1"), ready(page.state).libraryPage())
    }

    @Test
    fun a_quota_reached_says_so() {
        configured()
        core.seerrQuotaReached = true
        val page = RequestModel(core, SeerrKind.Movie, FakeCore.HARBOUR_NIGHTS, scope, io).apply { load() }
        page.request()
        assertEquals("Your request quota is reached.", page.error)
        assertTrue("the page is still offered", ready(page.state).canRequest)
    }

    @Test
    fun the_search_ends_with_what_is_not_on_the_server() {
        configured()
        val search = SearchModel(core, scope, io, pause = 0)
        search.type("harbour")
        assertEquals("the server's own results", listOf("The Quiet Harbour", "Harbour Lights"), ready(search.results).map { it.title })
        assertEquals("not on your server: what the server does not hold", listOf("Harbour Nights"), search.elsewhere.map { it.title })
        search.type("")
        assertEquals(emptyList<Any>(), search.elsewhere)
    }

    @Test
    fun a_title_requested_from_the_search_shows_pending_on_the_way_back() {
        configured()
        val search = SearchModel(core, scope, io, pause = 0)
        search.type("harbour")
        assertNull("nobody asked for it", search.elsewhere.single().status)
        RequestModel(core, SeerrKind.Movie, FakeCore.HARBOUR_NIGHTS, scope, io).apply { load() }.request()
        search.refreshElsewhere()
        assertEquals("Pending", search.elsewhere.single().status)
    }

    @Test
    fun a_forget_that_fails_says_so() {
        val model = configured()
        core.seerrForgetFails = true
        model.address = ""
        model.save()
        assertEquals("Seerr's address cannot be kept: no space left", model.said)
        assertTrue("said as a failure", model.failed)
        assertTrue("the field says nothing is saved", model.keySaved)
        assertTrue(core.seerrSettings().configured)
    }

    @Test
    fun signing_out_forgets_the_key() {
        configured()
        core.signOut()
        core.signIn(ADDRESS, USER, PASSWORD)
        assertFalse(core.seerrSettings().configured)
        assertFalse("the Home offers Discover", HomeModel(core, scope, io).apply { load() }.discover)
    }

    @Test
    fun the_key_is_in_no_log_record_or_saved_state() {
        val model = configured()
        assertFalse("the key is in the model's text", model.toString().contains(FakeCore.SEERR_KEY))
        val kept = preferences.all.values.joinToString()
        assertFalse("the key is kept in clear: $kept", kept.contains(FakeCore.SEERR_KEY))
        val pages = saved(listOf(Kept(Page.Discover), Kept(Page.Request(SeerrKind.Tv, FakeCore.COPPER_COAST, "Copper Coast"))))
        assertFalse("the key is in the saved state", pages.toString().contains(FakeCore.SEERR_KEY))
        assertEquals(
            "the pages come back as they were",
            listOf(Page.Discover, Page.Request(SeerrKind.Tv, FakeCore.COPPER_COAST, "Copper Coast")),
            pagesOf(pages).map { it.page },
        )
    }
}
