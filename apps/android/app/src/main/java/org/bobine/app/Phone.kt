package org.bobine.app

import android.content.Context
import java.io.File
import org.bobine.core.BobineCore
import org.bobine.core.Downloads
import org.bobine.core.KeystoreSealer
import org.bobine.core.RustCore
import org.bobine.core.RustDownloads
import org.bobine.core.SealedTokens

/**
 * The one core and the one queue of downloads of the app's process: the screens and the workers
 * share them, so two queues never bring the same file. A worker started with the app closed
 * restores the session of the last start (no request) before it downloads or syncs.
 */
object Phone {
    private var core: RustCore? = null
    private var downloads: Downloads? = null

    /** The tests' downloads, in place of the core's. */
    @Volatile
    var fake: Downloads? = null

    @Synchronized
    fun core(context: Context): BobineCore = rust(context)

    @Synchronized
    fun downloads(context: Context): Downloads {
        fake?.let { return it }
        downloads?.let { return it }
        val app = context.applicationContext
        // The app's own storage, as data: the system never clears it as it clears a cache.
        val root = app.getExternalFilesDir(null) ?: app.filesDir
        return RustDownloads(rust(app), File(root, "downloads")).also { downloads = it }
    }

    /** The core, its session restored when the process starts for a worker. */
    @Synchronized
    fun restored(context: Context): Downloads {
        val made = core == null
        val downloads = downloads(context)
        if (made && fake == null) runCatching { core?.restore() }
        return downloads
    }

    private fun rust(context: Context): RustCore = core ?: run {
        val app = context.applicationContext
        RustCore(app, SealedTokens(app.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE), KeystoreSealer()))
            .also { core = it }
    }
}
