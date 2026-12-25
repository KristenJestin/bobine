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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.bobine.core.BobineCore
import org.bobine.core.Picture
import org.bobine.core.PictureKind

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

    /**
     * The image, from memory, the disk or the server; null when it cannot be had. Only what
     * decodes is kept (a proxy's page answered in its place is not); a file kept that no longer
     * decodes, or that went away while it was read, is asked of the server again.
     */
    suspend fun load(picture: Picture, width: Int): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = key(picture, width)
        memory.get(key)?.let { return@withContext it }
        val file = file(picture, width)
        val kept = if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null
        if (kept != null) {
            decode(kept)?.let { bitmap ->
                // Read last, removed last when the folder is too full.
                file.setLastModified(System.currentTimeMillis())
                return@withContext bitmap.also { memory.put(key, it) }
            }
            file.delete()
        }
        val bytes = fetching.withPermit { runCatching { fetch(picture, width) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() } ?: return@withContext null
        val bitmap = decode(bytes) ?: return@withContext null
        // Signed out meanwhile: the page that asked is gone, and nothing of the account is kept.
        ensureActive()
        keep(file, bytes)
        bitmap.also { memory.put(key, it) }
    }

    /** A TMDb picture is Seerr's (#246), fetched by the core without the key; any other the server's. */
    private fun fetch(picture: Picture, width: Int): ByteArray =
        if (picture.item == TMDB) core.seerrImage(picture.tag, width) else core.image(picture, width)

    /** Where [picture] at [width] is kept on the disk. */
    fun file(picture: Picture, width: Int) = File(folder, name(key(picture, width)))

    /**
     * Written beside, then moved: a file half written is never read as an image. Past [limit],
     * the files read longest ago go first.
     */
    private fun keep(file: File, bytes: ByteArray) {
        runCatching {
            folder.mkdirs()
            val part = File(folder, "${file.name}.part")
            part.writeBytes(bytes)
            part.renameTo(file)
            trim(keeping = file)
        }
    }

    @Synchronized
    private fun trim(keeping: File) {
        val files = folder.listFiles()?.filter { it.isFile && it != keeping }.orEmpty().sortedBy { it.lastModified() }
        var size = files.sumOf { it.length() } + keeping.length()
        for (old in files) {
            if (size <= limit) break
            val length = old.length()
            if (old.delete()) size -= length
        }
    }

    private fun key(picture: Picture, width: Int) = "${picture.item}/${picture.kind}/${picture.tag}/$width"

    private fun name(key: String) =
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    override fun toString() = "Images"

    companion object {
        /** How much of the disk the images may take: a few thousand posters. */
        const val DISK_LIMIT = 100L * 1024 * 1024

        /** Forgets every image kept on the disk: the account that saw them signed out. */
        fun forget(cache: File) {
            File(cache, "images").deleteRecursively()
        }

        /** The widths images are asked at, as the desktop asks them (`bobine_core::images`). */
        const val POSTER = 300
        const val PHOTO = 200
        const val STILL = 480
        const val BACKDROP = 1280
        const val LOGO = 600

        /** The item of a TMDb picture: no item of a server is named so. */
        const val TMDB = "tmdb"
    }
}

/** A picture of TMDb, by its path there (`/abc.jpg`), kept as the server's are. */
fun tmdbPicture(path: String?): Picture? = path?.let { Picture(Images.TMDB, PictureKind.Primary, it) }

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

/**
 * A title's logo from the server, once it is here: null until then, where there is none, and when
 * it cannot be had. The Home's featured title and a title's page (#373) draw it in place of the name.
 */
@Composable
internal fun serverLogo(logo: Picture?): ImageBitmap? {
    val images = LocalImages.current
    val bitmap by produceState(logo?.let { images?.cached(it, Images.LOGO) }, logo) {
        value = logo?.let { images?.cached(it, Images.LOGO) }
        if (value == null && logo != null && images != null) value = images.load(logo, Images.LOGO)
    }
    return bitmap
}
