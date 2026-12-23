package org.bobine.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A title's trailer (#245): the server's in the app's player, one elsewhere in the phone's app for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrailerTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test
    fun a_trailer_elsewhere_opens_outside_the_app() {
        val address = "https://www.youtube.com/watch?v=aBcDeFgHiJk"
        assertTrue(openOutside(app, address))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started?.action)
        assertEquals(Uri.parse(address), started?.data)
        // An ordinary view: no component of ours, nothing of the server riding with it.
        assertNull(started?.component)
        assertNull(started?.extras)
        assertTrue("started outside an activity, it needs its own task", started!!.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    /** The server's player: what it was asked. */
    private class Asked : ServerPlayer {
        val asked = mutableListOf<String>()

        override fun play(item: String, version: String?, quality: Long?): ServerPlayback {
            asked += "play $item"
            return FakeServerPlayback()
        }

        override fun playNext(item: String, version: String?, quality: Long?): ServerPlayback {
            asked += "next $item"
            return FakeServerPlayback()
        }

        override fun trailer(item: String): ServerPlayback {
            asked += "trailer $item"
            return FakeServerPlayback()
        }
    }

    @Test
    fun a_trailer_on_the_server_plays_in_the_app_player() {
        val player = Asked()
        player.open(PlayRequest("f1", trailer = true))
        player.open(PlayRequest("f1"))
        player.open(PlayRequest("e2", next = true))
        assertEquals(listOf("trailer f1", "play f1", "next e2"), player.asked)
    }
}
