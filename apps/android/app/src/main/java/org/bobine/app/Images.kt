package org.bobine.app

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Picture

/**
 * The server's images, fetched by the core ([BobineCore.image]: the token goes in a header, the app
 * never sees an address), kept decoded in memory and as bytes in the app's cache folder, by item,
 * kind, tag and width: a tag changes when its image does, so nothing kept is ever stale. Nothing
 * of an image is logged.
 */
class Images(
    private val core: BobineCore,
    cache: File,
    private val limit: Long = DISK_LIMIT,
    private val decode: (ByteArray) -> ImageBitmap? = ::decoded,
) {
    private val folder = File(cache, "images")

    /** An eighth of what the app may hold, counted in the bitmaps' bytes. */
    private val memory = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    /** At most four images asked of the server at once: a fast fling asks many. */
    private val fetching = Semaphore(4)

    /** The image already decoded, without waiting: a row scrolled back shows it at once. */
    fun cached(picture: Picture, width: Int): ImageBitmap? = memory.get(key(picture, width))

    /** The image, from memory, the disk or the server; null when it cannot be had. */
    suspend fun load(picture: Picture, width: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = key(picture, width)
        memory.get(key)?.let { return@withContext it }
        val file = file(picture, width)
        val bytes = if (file.exists()) {
            file.readBytes()
        } else {
            fetching.withPermit { runCatching { core.image(picture, width) }.getOrNull() }
                ?.takeIf { it.isNotEmpty() }
                ?.also { keep(file, it) }
        } ?: return@withContext null
        decode(bytes)?.also { memory.put(key, it) }
    }

    /** Where [picture] at [width] is kept on the disk. */
    fun file(picture: Picture, width: Int) = File(folder, name(key(picture, width)))

    /** Written beside, then moved: a file half written is never read as an image. */
    private fun keep(file: File, bytes: ByteArray) {
        runCatching {
            folder.mkdirs()
            val part = File(folder, "${file.name}.part")
            part.writeBytes(bytes)
            part.renameTo(file)
        }
    }

    private fun key(picture: Picture, width: Int) = "${picture.item}/${picture.kind}/${picture.tag}/$width"

    private fun name(key: String) =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    override fun toString() = "Images"

    companion object {
        /** How much of the disk the images may take: a few thousand posters. */
        const val DISK_LIMIT = 100L * 1024 * 1024

        /** The widths images are asked at, as the desktop asks them (`bobine_core::images`). */
        const val POSTER = 300
        const val PHOTO = 200
        const val STILL = 480
        const val BACKDROP = 1280
    }
}

private fun decoded(bytes: ByteArray): ImageBitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()

val LocalImages = staticCompositionLocalOf<Images?> { null }

/**
 * An image of the server in [modifier]'s box, faded in once it is there; the box's own ground
 * until then, or for good when there is none.
 */
@Composable
fun ServerImage(
    picture: Picture?,
    width: Int,
    modifier: Modifier = Modifier,
    scale: ContentScale = ContentScale.Crop,
) {
    val images = LocalImages.current
    val bitmap by produceState(picture?.let { images?.cached(it, width) }, picture, width) {
        // Another picture in the same place (a list reusing it) drops the one shown before.
        value = picture?.let { images?.cached(it, width) }
        if (value == null && picture != null && images != null) value = images.load(picture, width)
    }
    val shown by animateFloatAsState(if (bitmap != null) 1f else 0f, tween(260), label = "image")
    Box(modifier.background(Raised)) {
        bitmap?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize().alpha(shown), contentScale = scale) }
    }
}
