package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.EpisodeRow
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
import org.bobine.core.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The film's and the series' pages, tidier (#258): the series' main button, its scroll, the film's one version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TidyPagesTest {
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

    private val lowWater = FakeCore.EPISODES.getValue(FakeCore.SEASON_2)[0]
    private val bellTower = FakeCore.EPISODES.getValue(FakeCore.SEASON_2)[1]
    private val firstLight = FakeCore.EPISODES.getValue(FakeCore.SEASON_1)[0]

    @Test
    fun a_series_started_offers_to_resume_its_episode() {
        assertEquals("Resume S2 · E1", seriesPlayLabel(lowWater))
    }

    @Test
    fun a_series_offers_to_play_its_next_episode() {
        assertEquals("Play S2 · E2", seriesPlayLabel(bellTower))
    }

    @Test
    fun a_series_all_watched_offers_to_play_its_first_episode_again() {
        assertEquals("Play again S1 · E1", seriesPlayLabel(firstLight))
        // A series never started may have nothing next either: its first episode is not watched.
        assertEquals("Play S1 · E1", seriesPlayLabel(firstLight.copy(watched = false)))
        core.seriesWatched = true
        val model = SeriesModel(core, "s1", scope, io)
        model.load()
        val series = ready(model.state)
        assertNull(series.next)
        assertEquals("First Light", series.again?.title)
    }

    @Test
    fun an_episode_without_a_number_says_play_alone() {
        val unnumbered: EpisodeRow = bellTower.copy(seasonNumber = null, number = null)
        assertEquals("Play", seriesPlayLabel(unnumbered))
        assertEquals("Resume", seriesPlayLabel(unnumbered.copy(progress = 0.5f)))
    }

    @Test
    fun a_page_opened_for_the_episode_to_watch_scrolls_to_it_once() {
        val model = SeriesModel(core, "s1", scope, io, toNext = true)
        model.load()
        assertEquals("the page does not go to the episode to watch", lowWater.id, model.landing)
        model.landed()
        model.refresh()
        assertNull("a refresh scrolls the page again", model.landing)
        model.choose(FakeCore.SEASON_1)
        model.choose(FakeCore.SEASON_2)
        assertNull("a season chosen again scrolls the page", model.landing)

        val fromItsPoster = SeriesModel(core, "s1", scope, io)
        fromItsPoster.load()
        assertNull("opened from its poster, the page leaves the top", fromItsPoster.landing)

        val onAnotherSeason = SeriesModel(core, "s1", scope, io, opening = FakeCore.SEASON_1, toNext = true)
        onAnotherSeason.load()
        assertEquals(FakeCore.SEASON_1, onAnotherSeason.season)
        assertNull("the episode to watch is not on the season shown", onAnotherSeason.landing)
    }

    @Test
    fun a_card_of_an_episode_opens_its_series_for_that_episode() {
        assertEquals(Page.Series("s1", toNext = true), FakeCore.LOW_WATER.page())
        assertEquals(Page.Series("s1"), FakeCore.SERIES_CARDS.first().page())
        assertEquals(Opens.Series, FakeCore.LOW_WATER.opens)
    }

    @Test
    fun a_film_with_one_version_says_it_in_one_line() {
        val one = Version("v1080", "1080p", listOf("English · AAC 5.1"), listOf("English · SRT", "French · SRT"))
        assertEquals("1080p · English · AAC 5.1 · 2 subtitles", versionLine(one))
        assertEquals("1080p · English · AAC 5.1 · 1 subtitle", versionLine(one.copy(subtitles = listOf("English · SRT"))))
        assertEquals("1080p · English · AAC 5.1 · No subtitles", versionLine(one.copy(subtitles = emptyList())))
        val dubbed = one.copy(audio = listOf("English · AAC 5.1", "French · AC-3 5.1"))
        assertEquals("1080p · 2 audio tracks · 2 subtitles", versionLine(dubbed))
        assertEquals("1080p · No subtitles", versionLine(one.copy(audio = emptyList(), subtitles = emptyList())))
    }
}
