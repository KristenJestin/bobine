package org.bobine.app

import org.bobine.core.NextEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The next episode's count down at the end of a film, on a clock the test moves. */
class UpNextTest {
    private var clock = 1_000_000L
    private val upNext = UpNext { clock }
    private val following = NextEpisode("e22", "S2 · E2 · Bell Tower")

    @Test
    fun the_next_episode_plays_after_ten_seconds() {
        upNext.offer(following, byItself = true)
        assertEquals(10, upNext.secondsLeft())
        clock += 3_500
        assertEquals(7, upNext.secondsLeft())
        assertNull("played before its count", upNext.take())
        clock += 6_500
        assertEquals(following, upNext.take())
        assertNull("played twice", upNext.take())
    }

    @Test
    fun a_tap_plays_it_at_once() {
        upNext.offer(following, byItself = true)
        assertEquals(following, upNext.take(asked = true))
    }

    @Test
    fun the_cross_cancels_it() {
        upNext.offer(following, byItself = true)
        clock += 4_000
        upNext.cancel()
        clock += 10_000
        assertNull(upNext.take())
        assertNull(upNext.episode)
    }

    @Test
    fun the_film_playing_on_cancels_it() {
        upNext.offer(following, byItself = true)
        clock += 2_000
        // A seek back from the end: the screen cancels the card as the film plays on.
        upNext.cancel()
        clock += 20_000
        assertNull(upNext.take())
    }

    @Test
    fun the_next_episode_waits_for_a_tap_when_the_setting_is_off() {
        upNext.offer(following, byItself = false)
        assertNull("counted with the setting off", upNext.secondsLeft())
        clock += 60_000
        assertNull("played with no tap", upNext.take())
        assertEquals(following, upNext.take(asked = true))
    }
}
