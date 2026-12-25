package org.bobine.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.SealedTokens
import org.bobine.core.SeasonRow
import org.bobine.core.UpcomingEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The episodes to come on a series' page (#355): asked once the page shows, kept through a change
 * of season, the lines of the season shown, and what waits so that nothing moves. The days are
 * the core's words, never the day the test runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpcomingTest {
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

    private fun model() = SeriesModel(core, "s1", scope, io).also { it.load() }

    private fun lines(model: SeriesModel) = upcomingLines(model.upcoming, (model.state as Load.Ready).value.seasons, model.season)

    @Test
    fun a_season_under_way_with_two_episodes_to_come_lists_both_under_its_episodes_with_their_days() {
        core.upcoming = listOf(NEAP, SPRING_TIDE)
        val model = model()
        assertTrue("the page did not show: ${model.state}", model.state is Load.Ready)
        assertEquals("the page does not hold what the core said", listOf(NEAP, SPRING_TIDE), model.upcoming)
        assertEquals(FakeCore.SEASON_2, model.season)
        assertEquals(
            "the season under way does not list its two episodes to come",
            listOf(
                UpcomingLine("3. Neap", "Tomorrow", "Episode 3, Neap, Tomorrow"),
                UpcomingLine("4. Spring Tide", "Friday", "Episode 4, Spring Tide, Friday"),
            ),
            lines(model),
        )
    }

    @Test
    fun an_episode_airing_today_tomorrow_within_the_week_and_next_year_says_its_day_as_the_core_does() {
        val days = listOf("Today", "Tomorrow", "Friday", "14 January 2028")
        val upcoming = days.mapIndexed { at, day -> UpcomingEpisode(2, at + 3, null, day) }
        assertEquals(
            "a day is not the core's, or an episode without a title has no name",
            listOf(
                UpcomingLine("Episode 3", "Today", "Episode 3, Today"),
                UpcomingLine("Episode 4", "Tomorrow", "Episode 4, Tomorrow"),
                UpcomingLine("Episode 5", "Friday", "Episode 5, Friday"),
                UpcomingLine("Episode 6", "14 January 2028", "Episode 6, 14 January 2028"),
            ),
            upcomingLines(upcoming, SEASONS, FakeCore.SEASON_2),
        )
    }

    @Test
    fun the_next_season_has_only_a_first_date_on_the_last_season() {
        val next = UpcomingEpisode(3, 1, "High Water", "14 January")
        assertEquals(
            "the last season does not close on the next season's date",
            listOf(
                UpcomingLine("3. Neap", "Tomorrow", "Episode 3, Neap, Tomorrow"),
                UpcomingLine("Season 3 · 14 January", null, "Season 3, 14 January"),
            ),
            upcomingLines(listOf(NEAP, next), SEASONS, FakeCore.SEASON_2),
        )
        assertEquals(
            "a season not started yet is not said alone",
            listOf(UpcomingLine("Season 3 · 14 January", null, "Season 3, 14 January")),
            upcomingLines(listOf(next), SEASONS, FakeCore.SEASON_2),
        )
        assertEquals("an earlier season shows what is to come of another", emptyList<UpcomingLine>(), upcomingLines(listOf(NEAP, next), SEASONS, FakeCore.SEASON_1))
    }

    @Test
    fun a_season_on_the_server_lists_its_own_episodes_to_come_and_no_other() {
        val third = SeasonRow("s3", "Season 3", 0, number = 3)
        val first = UpcomingEpisode(3, 1, "High Water", "14 January")
        assertEquals(
            "a season on the server does not list its first episode as its own",
            listOf(UpcomingLine("1. High Water", "14 January", "Episode 1, High Water, 14 January")),
            upcomingLines(listOf(first), SEASONS + third, "s3"),
        )
        assertEquals("a season that is no longer the last says the next one's date", emptyList<UpcomingLine>(), upcomingLines(listOf(first), SEASONS + third, FakeCore.SEASON_2))
    }

    @Test
    fun nothing_known_shows_nothing() {
        val model = model()
        assertTrue("the page did not show: ${model.state}", model.state is Load.Ready)
        assertTrue("the core was not asked once the page showed: ${core.asked}", "upcoming s1" in core.asked)
        assertEquals("nothing known shows a line", emptyList<UpcomingLine>(), lines(model))
        val unnumbered = SEASONS.map { it.copy(number = null) }
        assertEquals("a season of no known number shows a line", emptyList<UpcomingLine>(), upcomingLines(listOf(NEAP), unnumbered, FakeCore.SEASON_2))
    }

    @Test
    fun no_server_asks_nothing_to_come() {
        core.signOut()
        val model = model()
        assertTrue("the page showed signed out: ${model.state}", model.state is Load.Failed)
        assertFalse("the episodes to come were asked of a page that did not show: ${core.asked}", core.asked.any { it.startsWith("upcoming") })
    }

    @Test
    fun the_answer_comes_after_the_page_and_its_episodes() {
        core.upcoming = listOf(NEAP)
        model()
        val order = core.asked.filter { it.startsWith("series") || it.startsWith("episodes") || it.startsWith("upcoming") }
        assertEquals("the episodes to come are not asked after the page", listOf("series s1", "episodes ${FakeCore.SEASON_2}", "upcoming s1"), order)
    }

    @Test
    fun the_answer_waits_while_what_is_under_it_is_on_the_screen() {
        assertTrue("the cast on the screen under the episodes would move", holdsUpcoming(listOf("header", "seasons", "e1", "e2", UNDER_UPCOMING), scrolled = true))
        assertTrue("the cast under the part itself would move", holdsUpcoming(listOf("e2", "upcoming", UNDER_UPCOMING), scrolled = true))
        assertTrue("the similar titles of a series with no cast would move", holdsUpcoming(listOf("e1", "e2", SIMILAR), scrolled = true))
        assertFalse("nothing under the part on the screen, yet it waits", holdsUpcoming(listOf("header", "seasons", "e1"), scrolled = true))
        assertFalse("the list keeps the cast in place when it is first, yet it waits", holdsUpcoming(listOf(UNDER_UPCOMING), scrolled = true))
    }

    @Test
    fun a_short_season_whose_cast_is_on_the_screen_at_the_opening_does_not_wait() {
        assertFalse("a short season would never show its episodes to come", holdsUpcoming(listOf("header", "seasons", "e1", "e2", UNDER_UPCOMING), scrolled = false))
    }

    @Test
    fun the_answer_is_kept_through_a_change_of_season_and_asked_again_at_the_refresh() {
        core.upcoming = listOf(NEAP)
        val model = model()
        model.choose(FakeCore.SEASON_1)
        assertEquals("a change of season asked again", 1, core.asked.count { it == "upcoming s1" })
        assertEquals("a change of season lost the answer", listOf(NEAP), model.upcoming)
        assertEquals("the first season shows the second's episodes to come", emptyList<UpcomingLine>(), lines(model))
        core.upcoming = listOf(SPRING_TIDE)
        model.refresh()
        assertEquals("the refresh did not ask again", 2, core.asked.count { it == "upcoming s1" })
        assertEquals("the refresh did not take the new answer", listOf(SPRING_TIDE), model.upcoming)
    }

    private companion object {
        val NEAP = UpcomingEpisode(2, 3, "Neap", "Tomorrow")
        val SPRING_TIDE = UpcomingEpisode(2, 4, "Spring Tide", "Friday")
        val SEASONS = listOf(SeasonRow(FakeCore.SEASON_1, "Season 1", 0, number = 1), SeasonRow(FakeCore.SEASON_2, "Season 2", 2, number = 2))
    }
}
