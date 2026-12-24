package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.EpisodeRow
import org.bobine.core.Opens
import org.bobine.core.SealedTokens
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
    fun a_card_of_an_episode_opens_its_series_at_its_top() {
        assertEquals(Page.Series("s1"), FakeCore.LOW_WATER.page())
        assertEquals(Page.Series("s1"), FakeCore.SERIES_CARDS.first().page())
        assertEquals(Opens.Series, FakeCore.LOW_WATER.opens)
    }
}
