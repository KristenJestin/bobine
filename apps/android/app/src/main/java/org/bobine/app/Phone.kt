package org.bobine.app

import android.content.Context
import android.os.Environment
import java.io.File
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.DownloadRow
import org.bobine.core.DownloadedTitle
import org.bobine.core.Downloads
import org.bobine.core.DownloadsPage
import org.bobine.core.RunEnd
import org.bobine.core.ServerPlayback
import org.bobine.core.Stop
import org.bobine.core.KeystoreSealer
import org.bobine.core.RefusedCore
import org.bobine.core.RustCore
import org.bobine.core.RustDownloads
import org.bobine.core.SealedTokens

/**
 * The core of the app's process and its one queue of downloads. Each start of the activity makes
 * its core afresh, as before the downloads ([open]): a damaged account file is found and refused
 * then, and the refused core's sign-in starts afresh. The downloads follow the last core made
 * (a refused one's, once its sign-in made it), so the screens and the workers share one engine and
 * two never bring the same file. A worker started with the app closed makes the core, whose
 * session the downloads restore themselves (no request).
 */
object Phone {
    private var core: BobineCore? = null
    private var downloads: Downloads? = null

    /** The tests' downloads, in place of the core's. */
    @Volatile
    var fake: Downloads? = null

    /** The tests' core, in place of the one a worker makes. */
    @Volatile
    var fakeCore: BobineCore? = null

    /** A core made for a start of the activity; refused, one that says why ([RustCore.open]). */
    @Synchronized
    fun open(context: Context): BobineCore {
        val app = context.applicationContext
        val tokens = SealedTokens(app.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE), KeystoreSealer())
        return RustCore.open(app, tokens).also { core = it }
    }

    /** The last core made, else one made now: a worker's, with the app closed. */
    @Synchronized
    fun core(context: Context): BobineCore = fakeCore ?: core ?: open(context)

    /** The downloads of whoever is signed in on the last core made. */
    @Synchronized
    fun downloads(context: Context): Downloads {
        fake?.let { return it }
        downloads?.let { return it }
        val app = context.applicationContext
        // Not kept: the storage may come back.
        val folder = downloadsFolder(app.getExternalFilesDir(null)) ?: return NoStorage
        return RustDownloads({ rust(core(app)) }, folder).also { downloads = it }
    }

    /** The Rust core under [core]: a refused core's own once its sign-in made it afresh. */
    private fun rust(core: BobineCore): RustCore? = when (core) {
        is RustCore -> core
        is RefusedCore -> core.madeAfresh as? RustCore
        else -> null
    }
}

/**
 * Where the downloads live: the app's own folder on the phone's storage, as data the system never
 * clears as it clears a cache. None while that storage is missing ([state] says it is not mounted).
 */
fun downloadsFolder(external: File?, state: (File) -> String = Environment::getExternalStorageState): File? =
    external?.takeIf { state(it) == Environment.MEDIA_MOUNTED }?.let { File(it, "downloads") }

/** Why nothing downloads while the storage that holds the downloads is missing. */
const val NO_STORAGE = "The phone's storage is unavailable: the downloads come back with it."

/**
 * The downloads while their storage is missing: none, and every new one refused with [NO_STORAGE],
 * rather than the app's internal folder, where the downloads would look gone and new ones would
 * go to a second place.
 */
object NoStorage : Downloads {
    private fun refused(): Nothing = throw CoreException(NO_STORAGE)

    override fun page(): DownloadsPage = refused()

    override fun status(id: String): DownloadRow? = null

    override fun downloadFilm(id: String, version: String?) = refused()

    override fun downloadEpisode(id: String, version: String?) = refused()

    override fun downloadSeason(series: String, season: String): Int = refused()

    override fun downloadNext(series: String, count: Int): Int = refused()

    /** Nothing to bring. */
    override fun run(stop: Stop) = RunEnd.FINISHED

    override fun pause(id: String) = refused()

    override fun resume(id: String) = refused()

    override fun startUpdate(id: String) = refused()

    override fun remove(id: String) = refused()

    override fun recordPlay(id: String, positionMs: Long, ended: Boolean) = refused()

    /** The journal lives on the storage too: nothing to tell. */
    override fun sync() = true

    /** The start goes to the Home, which says whether the server answers. */
    override fun serverAnswers() = true

    override fun play(id: String, offline: Boolean): ServerPlayback = refused()

    override fun title(id: String): DownloadedTitle? = null
}
