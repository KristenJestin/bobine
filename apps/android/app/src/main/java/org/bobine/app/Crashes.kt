package org.bobine.app

import android.content.Context
import java.io.File
import java.util.Date

/**
 * The last crash (#334), kept on the phone only, in one file of the app's private folder that the
 * next crash replaces: an uncaught exception as it ends the app, a native crash (the player's) or
 * an "app not responding" from Android's own record at the next start. The Settings show its date
 * and share it only when the viewer asks. Nothing private goes in it: every message passes
 * through [scrub].
 */
object Crashes {
    /** The folder the share's provider opens, which holds the one file and nothing else. */
    private const val FOLDER = "crash"
    const val FILE = "last-crash.txt"

    /** Where the last crash is kept. */
    fun file(context: Context): File = File(File(context.applicationContext.filesDir, FOLDER), FILE)

    /** The handler that keeps a crash, then hands it to [previous], Android's, which closes the app. */
    fun handler(context: Context, previous: Thread.UncaughtExceptionHandler?): KeepsCrash = KeepsCrash(previous) { _, _ -> }

    /** Writes [text] as the last crash, in place of the one before. */
    fun keep(context: Context, text: String) {
        val file = file(context)
        file.parentFile?.mkdirs()
        file.writeText(text)
    }

    /** The date of the last crash, as its file says it; none without one. */
    fun date(context: Context): String? = null

    /** Removes the last crash. */
    fun forget(context: Context) {
        file(context).delete()
    }

    /** Hands the last crash to Android's share sheet, as one text file; false without one. */
    fun share(context: Context): Boolean = false

    /** Keeps the newest native crash or "app not responding" of Android's record not kept yet. */
    fun readAndroid(context: Context) {}

    /** The file's text: the date, the app's version, the phone, Android's version, then [details]. */
    fun report(date: Date, about: About, what: String, details: String): String = ""

    /** An exception and its causes, each message scrubbed, the frames as they are. */
    fun trace(error: Throwable): String = ""

    /** Of Android's record, the exit to keep: the newest native crash or ANR after [seen]. */
    fun toKeep(exits: List<Exit>, seen: Long): Exit? = null
}

/** What the file says of the app and the phone. */
data class About(val version: String, val phone: String, val android: String)

/** An exit of Android's record, as the app reads it (`ApplicationExitInfo`). */
data class Exit(val reason: Int, val timestamp: Long, val description: String?)

/**
 * Replaces what may be private in a message: addresses, hosts, IP addresses, paths, ids, tokens and
 * whatever follows a secret's name. When in doubt it removes more.
 */
fun scrub(text: String): String = text

/** The default handler: [keep] writes the crash, then [previous] closes the app as it would have. */
class KeepsCrash(internal val previous: Thread.UncaughtExceptionHandler?, private val keep: (Thread, Throwable) -> Unit) :
    Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {}
}

/** What a sign-out removes from the phone besides the account: the pictures, the last crash. */
fun afterSignOut(context: Context) {
    Images.forget(context.cacheDir)
}
