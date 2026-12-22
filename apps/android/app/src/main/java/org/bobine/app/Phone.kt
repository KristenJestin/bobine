package org.bobine.app

import android.content.Context
import java.io.File
import org.bobine.core.BobineCore
import org.bobine.core.Downloads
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

    /** A core made for a start of the activity; refused, one that says why ([RustCore.open]). */
    @Synchronized
    fun open(context: Context): BobineCore {
        val app = context.applicationContext
        val tokens = SealedTokens(app.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE), KeystoreSealer())
        return RustCore.open(app, tokens).also { core = it }
    }

    /** The last core made, else one made now: a worker's, with the app closed. */
    @Synchronized
    fun core(context: Context): BobineCore = core ?: open(context)

    /** The downloads of whoever is signed in on the last core made. */
    @Synchronized
    fun downloads(context: Context): Downloads {
        fake?.let { return it }
        downloads?.let { return it }
        val app = context.applicationContext
        // The app's own storage, as data: the system never clears it as it clears a cache.
        val root = app.getExternalFilesDir(null) ?: app.filesDir
        return RustDownloads({ rust(core(app)) }, File(root, "downloads")).also { downloads = it }
    }

    /** The Rust core under [core]: a refused core's own once its sign-in made it afresh. */
    private fun rust(core: BobineCore): RustCore? = when (core) {
        is RustCore -> core
        is RefusedCore -> core.madeAfresh as? RustCore
        else -> null
    }
}
