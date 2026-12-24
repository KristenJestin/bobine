package org.bobine.app

import kotlinx.coroutines.runBlocking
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
    fun the_mark_empties_over_the_count() {
        upNext.offer(following, byItself = true)
        assertEquals(1f, upNext.share()!!, 0.001f)
        clock += 2_500
        assertEquals(0.75f, upNext.share()!!, 0.001f)
        clock += 9_000
        assertEquals(0f, upNext.share()!!, 0.001f)
        upNext.cancel()
        assertNull("the cross leaves a mark", upNext.share())
        upNext.offer(following, byItself = false)
        assertNull("no countdown, no mark", upNext.share())
    }

    @Test
    fun in_a_playlist_the_countdown_follows_it_and_is_off_after_the_last_title() = runBlocking {
        val after = NextEpisode("f2", "Amber Fields")
        val offered = offeredAtTheEnd(inPlaylist = true, after = after) { following }
        assertEquals("the series' next episode offered in a playlist", after, offered)
        upNext.offer(offered!!, byItself = true)
        clock += UP_NEXT_MS
        assertEquals(after, upNext.take())
        assertNull("something offered after the playlist's last title", offeredAtTheEnd(inPlaylist = true, after = null) { following })
        assertEquals("outside a playlist, the series' next episode", following, offeredAtTheEnd(inPlaylist = false, after = null) { following })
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
