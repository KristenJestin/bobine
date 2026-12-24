package org.bobine.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.system.exitProcess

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

    /** Where the newest exit of Android's record already read is kept, so a deleted one stays deleted. */
    private const val PREFS = "crashes"
    private const val SEEN = "android-seen"
    private const val DATE = "Date: "

    /** Where the last crash is kept. */
    fun file(context: Context): File = File(File(context.applicationContext.filesDir, FOLDER), FILE)

    /**
     * Set before anything else of the process ([BobineApp]): the handler that was there (Android's,
     * which closes the app) is called after. Set again, it wraps that one still, not itself.
     */
    fun install(context: Context) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        val previous = if (current is KeepsCrash) current.previous else current
        Thread.setDefaultUncaughtExceptionHandler(handler(context, previous))
    }

    /** The handler that keeps a crash, then hands it to [previous], Android's, which closes the app. */
    fun handler(context: Context, previous: Thread.UncaughtExceptionHandler?): KeepsCrash {
        val app = context.applicationContext
        return KeepsCrash(previous) { thread, error ->
            keep(app, report(Date(), about(app), "An uncaught exception in ${scrub(thread.name)}", trace(error)))
        }
    }

    /** Writes [text] as the last crash, in place of the one before; a half-written file never replaces it. */
    fun keep(context: Context, text: String) {
        val file = file(context)
        val folder = file.parentFile!!
        folder.mkdirs()
        val written = File(folder, "$FILE.new")
        written.writeText(text)
        if (!written.renameTo(file)) {
            written.delete()
            error("the crash could not be kept")
        }
    }

    /** The date of the last crash, as its file says it; none without one. */
    fun date(context: Context): String? {
        val first = runCatching { file(context).takeIf { it.isFile }?.useLines { it.firstOrNull() } }.getOrNull() ?: return null
        return first.removePrefix(DATE)
    }

    /** Removes the last crash. */
    fun forget(context: Context) {
        file(context).delete()
    }

    /**
     * Hands the last crash to Android's share sheet, as one text file the app it goes to may read
     * (the provider `<package>.crashes`, over its folder only); false without one.
     */
    fun share(context: Context): Boolean {
        val file = file(context).takeIf { it.isFile } ?: return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.crashes", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Bobine's last crash")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(FILE, uri)
        context.startActivity(Intent.createChooser(send, "Share the last crash").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    /**
     * Keeps the newest native crash or "app not responding" of Android's record not read yet
     * (Android 11 and later): Android writes them, the app may read its own. A crash the app kept
     * itself is in the record too, and is not kept twice.
     */
    fun readAndroid(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val app = context.applicationContext
        val manager = app.getSystemService(ActivityManager::class.java) ?: return
        val exits = runCatching {
            manager.getHistoricalProcessExitReasons(app.packageName, 0, 0).map { Exit(it.reason, it.timestamp, it.description) }
        }.getOrNull() ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong(SEEN, 0L)
        toKeep(exits, seen)?.let { exit ->
            val what = if (exit.reason == ApplicationExitInfo.REASON_ANR) "Not responding" else "A native crash"
            val details = exit.description?.let(::scrub) ?: "Android says nothing more."
            runCatching { keep(app, report(Date(exit.timestamp), about(app), what, details)) }
        }
        exits.maxOfOrNull { it.timestamp }?.takeIf { it > seen }?.let { prefs.edit().putLong(SEEN, it).apply() }
    }

    /** The file's text: the date, the app's version, the phone, Android's version, then [details]. */
    fun report(date: Date, about: About, what: String, details: String): String = buildString {
        append(DATE).append(SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(date)).append('\n')
        append("Bobine: ").append(about.version).append('\n')
        append("Phone: ").append(about.phone).append('\n')
        append("Android: ").append(about.android).append('\n')
        append("What: ").append(what).append('\n')
        append('\n')
        append(details.trimEnd()).append('\n')
    }

    /** An exception and its causes, each message scrubbed, the frames as they are (code, never data). */
    fun trace(error: Throwable): String = buildString {
        val written = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = error
        while (current != null && written.add(current)) {
            if (current !== error) append("Caused by: ")
            append(current.javaClass.name)
            current.message?.let { append(": ").append(scrub(it)) }
            append('\n')
            current.stackTrace.forEach { append("\tat ").append(it).append('\n') }
            current = current.cause
        }
    }

    /** Of Android's record, the exit to keep: the newest native crash or ANR after [seen]. */
    fun toKeep(exits: List<Exit>, seen: Long): Exit? = exits
        .filter { it.timestamp > seen && (it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == ApplicationExitInfo.REASON_ANR) }
        .maxByOrNull { it.timestamp }

    /** The app's version and code, the phone's maker and model, Android's version and API. */
    private fun about(context: Context): About {
        val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val version = info?.let { "${it.versionName ?: "?"} (${it.longVersionCode})" } ?: "?"
        return About(version, "${Build.MANUFACTURER} ${Build.MODEL}", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    }
}

/** What the file says of the app and the phone. */
data class About(val version: String, val phone: String, val android: String)

/** An exit of Android's record, as the app reads it (`ApplicationExitInfo`). */
data class Exit(val reason: Int, val timestamp: Long, val description: String?)

/** The packages a dotted name of a message may name and stay: code, never a server. */
private val CODE = listOf("java.", "javax.", "kotlin.", "kotlinx.", "android.", "androidx.", "dalvik.", "libcore.", "com.android.", "org.bobine.", "dev.jdtech.")

/** What follows a secret's name, up to a space or a separator. */
private val NAMED_SECRET = Regex("""(?i)\b(token|access[_-]?token|api[_-]?key|apikey|password|passwd|pw|secret|authorization|bearer)(\s*[=:]\s*|\s+)[^\s,;&)'"]+""")
private val URL = Regex("""[A-Za-z][A-Za-z0-9+.-]*://\S+""")
private val EMAIL = Regex("""[^\s@'"(<]+@[^\s@'")>]+""")

/** A path, from a slash after a space, a quote, a bracket or a separator: its names may be titles. */
private val PATH = Regex("""(?<![^\s'"(\[=:,])(?:/[^/\n'"]+)+/?""")
private val IPV4 = Regex("""(?<![\w.])\d{1,3}(?:\.\d{1,3}){3}(?::\d{1,5})?(?![\w.])""")
private val IPV6 = Regex("""(?<![\w:])\[?(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}\]?(?::\d{1,5})?(?![\w:])""")
private val GUID = Regex("""[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}""")
private val HEX = Regex("""(?<![0-9A-Za-z])[0-9A-Fa-f]{12,}(?![0-9A-Za-z])""")

/** A run long enough to be a token, with a digit in it: an identifier of code rarely has one. */
private val TOKEN_LIKE = Regex("""(?<![A-Za-z0-9_+/=-])(?=[A-Za-z0-9_+/=-]*\d)[A-Za-z0-9_+/=-]{20,}(?![A-Za-z0-9_+/=-])""")
private val HOST = Regex("""(?<![\w.-])[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+(?::\d{1,5})?(?![\w-])""")

/** A name with a port: a server of the home network (`nas:8096`). */
private val HOST_AND_PORT = Regex("""(?<![\w.-])[A-Za-z][A-Za-z0-9-]*:\d{2,5}(?!\d)""")

/**
 * Replaces what may be private in a message: addresses, hosts, IP addresses, paths, ids, tokens and
 * whatever follows a secret's name. When in doubt it removes more: a dotted name stays only when it
 * names code ([CODE]) or a native library (`libmpv.so`, what a native crash names); a version
 * (digits only) is kept.
 */
fun scrub(text: String): String {
    var out = NAMED_SECRET.replace(text) { "${it.groupValues[1]}${it.groupValues[2]}<secret>" }
    out = URL.replace(out, "<address>")
    out = EMAIL.replace(out, "<address>")
    out = PATH.replace(out, "<path>")
    out = IPV4.replace(out, "<address>")
    out = IPV6.replace(out) { if (it.value.count { c -> c == ':' } >= 2) "<address>" else it.value }
    out = GUID.replace(out, "<id>")
    out = HEX.replace(out) { if (it.value.any(Char::isDigit)) "<id>" else it.value }
    out = TOKEN_LIKE.replace(out, "<id>")
    out = HOST.replace(out) { found ->
        val name = found.value
        if (name.none(Char::isLetter) || CODE.any { name.startsWith(it) } || name.endsWith(".so")) name else "<host>"
    }
    out = HOST_AND_PORT.replace(out, "<host>")
    return out
}

/**
 * The default handler: [keep] writes the crash, then [previous] closes the app as it would have. A
 * crash while writing the crash changes nothing: it is dropped, and the app closes all the same.
 */
class KeepsCrash(internal val previous: Thread.UncaughtExceptionHandler?, private val keep: (Thread, Throwable) -> Unit) :
    Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        runCatching { keep(thread, error) }
        if (previous != null) {
            previous.uncaughtException(thread, error)
        } else {
            Process.killProcess(Process.myPid())
            exitProcess(10)
        }
    }
}

/** What a sign-out removes from the phone besides the account: the pictures, the last crash. */
fun afterSignOut(context: Context) {
    Images.forget(context.cacheDir)
    Crashes.forget(context)
}
