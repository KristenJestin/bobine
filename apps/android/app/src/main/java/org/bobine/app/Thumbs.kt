package org.bobine.app

import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.ServerPlayback
import org.bobine.core.Thumbnails

/**
 * The tiles of a film's thumbnails, fetched by the core as bytes and decoded here: the one under
 * the finger and its neighbours, a few kept. Used on the main thread.
 */
class Thumbs(private val playback: ServerPlayback) {
    var layout by mutableStateOf<Thumbnails?>(null)
        private set
    private val tiles = mutableStateMapOf<Int, ImageBitmap>()
    private val asked = mutableSetOf<Int>()

    /** How the film is cut, asked of the server once. */
    suspend fun load() {
        layout = withContext(Dispatchers.IO) { runCatching { playback.thumbnails() }.getOrNull() }
    }

    fun tile(n: Int): ImageBitmap? = tiles[n]

    /** Tile [n] first, then the ones beside it; those farther away go. */
    suspend fun fetchAround(n: Int) {
        val cut = layout ?: return
        val count = (cut.count + cut.columns * cut.rows - 1) / (cut.columns * cut.rows)
        tiles.keys.filter { abs(it - n) > 2 }.forEach { tiles.remove(it) }
        asked.retainAll { abs(it - n) <= 2 }
        for (tile in listOf(n, n + 1, n - 1)) {
            if (tile < 0 || tile >= count || tile in asked) continue
            asked += tile
            var picture: ImageBitmap? = null
            try {
                val bytes = withContext(Dispatchers.IO) { runCatching { playback.tile(tile) }.getOrNull() }
                picture = withContext(Dispatchers.Default) {
                    bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
                }
            } finally {
                // A tile that did not come, or whose fetch was cut short when the finger moved on
                // or lifted, is asked again the next time the finger reaches it.
                picture?.let { tiles[tile] = it } ?: asked.remove(tile)
            }
        }
    }
}
