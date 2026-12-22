package org.bobine.app

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.bobine.core.Thumbnails
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThumbsTest {
    /** A tile as the server sends it: a small picture. */
    private val picture = ByteArrayOutputStream().also {
        Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Test
    fun a_tile_whose_fetch_was_interrupted_is_asked_again() = runBlocking {
        val asked = CopyOnWriteArrayList<Int>()
        val fetching = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val playback = FakeServerPlayback(
            cut = Thumbnails(width = 320, height = 180, columns = 10, rows = 10, count = 660, interval = 10.0),
            tiles = { tile ->
                asked += tile
                if (asked.size == 1) {
                    fetching.countDown()
                    answer.await()
                }
                picture
            },
        )
        val thumbs = Thumbs(playback)
        thumbs.load()
        // The finger moves on, or lifts, while the first tile is on its way.
        val first = launch(Dispatchers.Default) { thumbs.fetchAround(0) }
        fetching.await()
        first.cancel()
        answer.countDown()
        first.join()

        thumbs.fetchAround(0)
        assertEquals("tile 0 was not asked again: $asked", 2, asked.count { it == 0 })
        assertNotNull(thumbs.tile(0))
    }
}
