package org.bobine.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screen acts once for each stream opened, whatever frames it missed (#280): a new quality may
 * load and play before the screen draws again, so the screen never sees it not loaded nor not
 * ready. The state is fed here as the screen would see it, one frame to the next; mpv is not
 * needed, and no race decides whether the frame is missed.
 */
class EachStreamOnTheEmulatorTest : EmulatorTest() {
    private val state = MutableStateFlow(PlayerState())

    /** The turning mark, as `PlayerScreen` sets it after a change of quality. */
    private val changing = AtomicBoolean(false)

    /** How many times the server's subtitle files were added. */
    private val added = AtomicInteger(0)

    private fun show() {
        rule.runOnUiThread {
            rule.activity.setContent {
                val seen by state.collectAsState()
                eachStream(seen, onLoaded = { added.incrementAndGet() }, onReady = { changing.set(false) })
            }
        }
        drawn()
    }

    /** What the screen sees next, on the main thread as mpv's events come. */
    private fun next(change: (PlayerState) -> PlayerState) {
        rule.runOnUiThread { state.value = change(state.value) }
        drawn()
    }

    /** The screen drew the state, and the effects it started ran. */
    private fun drawn() = repeat(3) { idle() }

    /** A first stream plays, its subtitles added. */
    private fun firstStreamPlays() {
        state.value = PlayerState(opened = 1)
        show()
        next { it.copy(loaded = true, picture = true, restarted = true) }
        assertEquals("the first stream's subtitles were not added", 1, added.get())
    }

    /** Another quality is opened and the turning mark set, in the same turn of the main thread, then [after] is what the screen sees next. */
    private fun changeQuality(after: (PlayerState) -> PlayerState) {
        rule.runOnUiThread {
            state.value = after(state.value.copy(opened = state.value.opened + 1, loaded = false, picture = false, restarted = false))
            changing.set(true)
        }
        drawn()
    }

    @Test
    fun a_stream_that_loads_and_plays_between_two_frames_lets_the_turning_mark_go() {
        firstStreamPlays()
        changeQuality { it.copy(loaded = true, picture = true, restarted = true) }
        assertFalse("the turning mark stayed over a stream that plays", changing.get())
    }

    @Test
    fun a_stream_that_loads_and_plays_between_two_frames_gets_the_servers_subtitles_once() {
        firstStreamPlays()
        changeQuality { it.copy(loaded = true, picture = true, restarted = true) }
        assertEquals("the new stream's subtitles were not added", 2, added.get())
        // The film goes on: nothing is added again.
        next { it.copy(position = 12.0) }
        next { it.copy(paused = true) }
        assertEquals("the subtitles were added again to the same stream", 2, added.get())
    }

    @Test
    fun a_stream_slow_to_load_keeps_the_turning_mark_until_its_first_picture() {
        firstStreamPlays()
        changeQuality { it }
        assertTrue("the turning mark left before the new stream loaded", changing.get())
        assertEquals("subtitles were added before the new stream loaded", 1, added.get())
        next { it.copy(loaded = true) }
        assertEquals("the new stream's subtitles were not added", 2, added.get())
        assertTrue("the turning mark left before the new stream's first picture", changing.get())
        next { it.copy(picture = true, restarted = true) }
        assertFalse("the turning mark stayed over the new stream's first picture", changing.get())
    }
}
