package org.bobine.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import kotlinx.coroutines.runBlocking
import org.bobine.core.Picture
import org.bobine.core.PictureKind
import org.bobine.core.SealedTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The images' cache, in a temporary folder, against the fake core: what it keeps, and how much. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImagesTest {
    @get:Rule
    val cache = TemporaryFolder()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val core = FakeCore(SealedTokens(preferences, FakeSealer()))

    @Before
    fun signIn() {
        preferences.edit().clear().commit()
        core.signIn(ADDRESS, USER, PASSWORD)
    }

    private fun poster(n: Int) = Picture("f$n", PictureKind.Primary, "poster-$n")

    /**
     * A decoder that knows a PNG by its first bytes: Robolectric's would make an image of anything.
     * Its image is a plain bitmap: Compose's `ImageBitmap(1, 1)` asks a colour space Robolectric lacks.
     */
    private fun decode(bytes: ByteArray): ImageBitmap? =
        if (bytes.size >= PNG.size && bytes.copyOf(PNG.size).contentEquals(PNG)) Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImageBitmap() else null

    private fun kept(): List<File> = File(cache.root, "images").listFiles()?.filter { it.isFile }.orEmpty()

    @Test
    fun a_body_that_is_not_an_image_is_not_kept() = runBlocking {
        core.images["poster-1"] = "<html>Sign in to the proxy</html>".toByteArray()
        val images = Images(core, cache.root, decode = ::decode)
        assertNull("a web page is shown as an image", images.load(poster(1), Images.POSTER))
        assertEquals("a body that is not an image is kept", emptyList<File>(), kept())

        // The server answers with the image now: it shows, and is kept.
        core.images["poster-1"] = PNG
        assertNotNull("the image is not asked again", Images(core, cache.root, decode = ::decode).load(poster(1), Images.POSTER))
        assertEquals(1, kept().size)
    }

    @Test
    fun a_file_that_cannot_be_read_is_asked_again() = runBlocking {
        core.images["poster-1"] = PNG
        val images = Images(core, cache.root, decode = ::decode)
        // There when looked for, unreadable when read: a folder in its place.
        images.file(poster(1), Images.POSTER).mkdirs()
        val shown = runCatching { images.load(poster(1), Images.POSTER) }
        assertTrue("reading the file crashed: ${shown.exceptionOrNull()}", shown.isSuccess)
        assertNotNull("the image is not asked of the server again", shown.getOrNull())
    }

    @Test
    fun the_image_cache_keeps_to_its_size() = runBlocking {
        val image = PNG + ByteArray(1_000)
        (1..5).forEach { core.images["poster-$it"] = image }
        val images = Images(core, cache.root, limit = 3L * image.size, decode = ::decode)
        (1..5).forEach { images.load(poster(it), Images.POSTER) }
        val size = kept().sumOf { it.length() }
        assertTrue("$size bytes kept, past the limit of ${3 * image.size}", size <= 3L * image.size)
        assertTrue("the last image asked is not kept", images.file(poster(5), Images.POSTER).isFile)
    }

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    }
}
