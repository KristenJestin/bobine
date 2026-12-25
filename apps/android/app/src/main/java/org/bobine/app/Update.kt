package org.bobine.app

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// The app offers its next version (#242): it reads the public releases of the repository on GitHub,
// without any account, and installs the APK a release carries once it has proved to be Bobine's,
// signed with the installed app's key. It shares nothing with the media server's client: its own
// requests, no `Authorization` header, nothing of the server.

/**
 * A version as Bobine names them (docs/releases.md): `0.3.0`, `0.3.0-beta.43`,
 * `0.3.0-alpha.feat-46-packages.4`, ordered as semantic versioning orders them: `beta.9` before
 * `beta.10`, a pre-release before its release.
 */
data class AppVersion(val major: Int, val minor: Int, val patch: Int, val pre: List<String> = emptyList()) : Comparable<AppVersion> {
    val stable: Boolean get() = pre.isEmpty()

    /** A release or a beta: the builds that look for their next version, and that are offered. */
    val looks: Boolean get() = stable || pre.first() == "beta"

    override fun compareTo(other: AppVersion): Int {
        val numbers = compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)
        if (numbers != 0) return numbers
        if (stable || other.stable) return if (stable == other.stable) 0 else if (stable) 1 else -1
        for (i in 0 until minOf(pre.size, other.pre.size)) {
            val identifier = identifier(pre[i], other.pre[i])
            if (identifier != 0) return identifier
        }
        return pre.size.compareTo(other.pre.size)
    }

    override fun toString(): String = "$major.$minor.$patch" + if (stable) "" else "-" + pre.joinToString(".")

    companion object {
        private val SHAPE = Regex("""(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?""")

        fun parse(text: String): AppVersion? {
            val match = SHAPE.matchEntire(text) ?: return null
            val (major, minor, patch, pre) = match.destructured
            return AppVersion(
                major.toIntOrNull() ?: return null,
                minor.toIntOrNull() ?: return null,
                patch.toIntOrNull() ?: return null,
                if (pre.isEmpty()) emptyList() else pre.split('.'),
            )
        }

        private fun numeric(identifier: String) = identifier.isNotEmpty() && identifier.all { it in '0'..'9' }

        /** Numbers compared as numbers, below words; words in ASCII order. */
        private fun identifier(a: String, b: String): Int = when {
            numeric(a) && numeric(b) -> a.toBigInteger().compareTo(b.toBigInteger())
            numeric(a) -> -1
            numeric(b) -> 1
            else -> a.compareTo(b)
        }
    }
}

/**
 * Whether a build of [installed] follows [candidate]: the releases, and the betas too when it gets
 * them ([betas], the Settings' Get the betas, #387). An alpha is never offered, and an alpha's or a
 * local build follows nothing.
 */
fun follows(installed: AppVersion, candidate: AppVersion, betas: Boolean): Boolean =
    installed.looks && candidate.looks && (candidate.stable || betas)

/**
 * Whether [candidate] is offered to a build of [installed]: followed, and newer than it, never a
 * version below the one installed. The one rule of a look and of an offer kept.
 */
fun offers(installed: AppVersion, candidate: AppVersion, betas: Boolean): Boolean =
    candidate > installed && follows(installed, candidate, betas)

/** The APK a release carries: where GitHub serves it, and its size in bytes. */
data class Asset(val url: String, val size: Long)

data class Release(val version: AppVersion, val apk: Asset)

/**
 * The newest release of [listing] (GitHub's list of releases, as JSON) [offers] to a build of
 * [installed], the betas too or not ([betas]), with its APK (`bobine-<version>.apk`); none when
 * there is no such release. A release without its APK, a draft and a tag that is no version are
 * passed over.
 */
fun newestOf(installed: AppVersion, listing: String, betas: Boolean): Release? {
    val releases = JSONArray(listing)
    var best: Release? = null
    for (i in 0 until releases.length()) {
        val release = releases.optJSONObject(i) ?: continue
        if (release.optBoolean("draft")) continue
        val tag = release.optString("tag_name")
        if (!tag.startsWith("v")) continue
        val version = AppVersion.parse(tag.substring(1)) ?: continue
        if (!offers(installed, version, betas)) continue
        val apk = apkOf(release, version) ?: continue
        if (best == null || version > best.version) best = Release(version, apk)
    }
    return best
}

private fun apkOf(release: JSONObject, version: AppVersion): Asset? {
    val assets = release.optJSONArray("assets") ?: return null
    for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        if (asset.optString("name") != "bobine-$version.apk") continue
        val url = asset.optString("browser_download_url")
        val size = asset.optLong("size")
        if (size > 0 && onGitHub(url)) return Asset(url, size)
    }
    return null
}

/** At most one look in this time, unless the viewer asks. */
const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

/** Whether a look is due at [now], the last one made at [last] (never: null). */
fun due(last: Long?, now: Long): Boolean = last == null || now - last >= CHECK_EVERY_MS || now < last

// The requests.

/** What a request answered: no redirect is ever followed by the [Web] itself. */
class Reply(val status: Int, val location: String?, val body: InputStream) : Closeable {
    override fun close() = body.close()
}

/**
 * The network as the update sees it: one GET, with a `User-Agent` and an `Accept` and no other
 * header of ours, following no redirect. The tests use a fake: they never reach GitHub.
 */
fun interface Web {
    fun get(url: URL, userAgent: String, accept: String): Reply
}

/** Android's own HTTPS client: a client of its own, apart from the media server's. */
object HttpsWeb : Web {
    override fun get(url: URL, userAgent: String, accept: String): Reply {
        val connection = url.openConnection() as? HttpsURLConnection ?: throw IOException("$url is not https")
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Accept", accept)
        val status = connection.responseCode
        val body = (if (status in 200..299) connection.inputStream else connection.errorStream) ?: ByteArrayInputStream(ByteArray(0))
        return Reply(
            status,
            connection.getHeaderField("Location"),
            object : FilterInputStream(body) {
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        connection.disconnect()
                    }
                }
            },
        )
    }
}

/** GitHub's hosts: its API, the release's page, and where it sends an asset's download. */
val GITHUB_HOSTS = setOf("api.github.com", "github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")

/** Redirects followed for one request, at most. */
const val MAX_REDIRECTS = 5

private val REDIRECTS = setOf(301, 302, 303, 307, 308)

/** [url] when it is https on one of [GITHUB_HOSTS]; refused otherwise. */
fun allowed(url: URL): URL {
    val host = url.host.lowercase(Locale.ROOT)
    if (url.protocol != "https" || host !in GITHUB_HOSTS || (url.port != -1 && url.port != 443) || url.userInfo != null) {
        throw IOException("${url.protocol}://$host is not GitHub's")
    }
    return url
}

private fun onGitHub(address: String): Boolean = runCatching { allowed(URL(address)) }.isSuccess

/**
 * GET [address], following GitHub's redirects by hand: each one https and on GitHub's hosts, and
 * [MAX_REDIRECTS] at most. Anything else is refused before it is asked.
 */
fun follow(web: Web, address: String, userAgent: String, accept: String): Reply {
    var url = allowed(URL(address))
    repeat(MAX_REDIRECTS + 1) {
        val reply = web.get(url, userAgent, accept)
        if (reply.status !in REDIRECTS) return reply
        val location = reply.location
        reply.close()
        if (location == null) throw IOException("GitHub redirected to nowhere")
        url = allowed(URL(url, location))
    }
    throw IOException("GitHub redirected more than $MAX_REDIRECTS times")
}

/** A download that ended before the release's size: the network was cut. */
class Cut : IOException("the download ended before its size")

/** A download larger than the release says: not the release's file. */
class NotTheRelease : IOException("the download is larger than the release's file")

/** The release's APK is no longer on GitHub: old betas are pruned. */
class Gone : IOException("the release's APK is no longer there")

/** The releases of the repository, as anyone reads them: the request says `Bobine/<version>`. */
class GitHub(private val web: Web, private val userAgent: String) {
    fun newest(installed: AppVersion, betas: Boolean): Release? = newestOf(installed, listing(), betas)

    private fun listing(): String = follow(web, RELEASES, userAgent, "application/vnd.github+json").use { reply ->
        if (reply.status != 200) throw IOException("GitHub answered ${reply.status}")
        // A list of a hundred releases weighs well under a megabyte: past this, it is not one.
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = reply.body.read(buffer)
            if (read < 0) break
            bytes.write(buffer, 0, read)
            if (bytes.size() > MAX_LISTING) throw IOException("GitHub's list of releases is over $MAX_LISTING bytes")
        }
        bytes.toString(Charsets.UTF_8.name())
    }

    /**
     * The APK of [release], into [file]; its [progress] from 0 to 1. A download cut, or not the
     * release's size, leaves no file.
     */
    fun download(release: Release, file: File, progress: (Float) -> Unit): File {
        file.parentFile?.mkdirs()
        try {
            follow(web, release.apk.url, userAgent, "application/octet-stream").use { reply ->
                if (reply.status == 404) throw Gone()
                if (reply.status != 200) throw IOException("GitHub answered ${reply.status}")
                val size = release.apk.size
                var total = 0L
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = reply.body.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > size) throw NotTheRelease()
                        out.write(buffer, 0, read)
                        progress(total.toFloat() / size)
                    }
                }
                if (total != size) throw Cut()
            }
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
        return file
    }

    companion object {
        /** One page of the releases, the newest first: a hundred holds the last betas and releases. */
        const val RELEASES = "https://api.github.com/repos/KristenJestin/bobine/releases?per_page=100"

        /** The most of the list of releases read: 8 MB. */
        const val MAX_LISTING = 8 * 1024 * 1024
    }
}

// The checks of the APK.

/** What Android says of an app, or of an APK: its package, its version code, its signers (SHA-256). */
data class Identity(val packageName: String, val versionCode: Long, val signers: Set<String>)

/** Android's package manager, as the checks see it; the tests use a fake. */
interface Packages {
    /** The installed app; none when it cannot be read. */
    fun installed(): Identity?

    /** The APK [apk]; none when it cannot be read. */
    fun archive(apk: File): Identity?

    /** Whether the viewer allowed Bobine to install apps. */
    fun canInstall(): Boolean
}

const val BOBINE = "org.bobine.app"
const val NOT_BOBINE = "This file is not Bobine's"
const val NOT_NEWER = "This file is not newer than Bobine"

/**
 * Why [apk] must not be installed over [installed], or null when it may: it is `org.bobine.app`,
 * signed by exactly the installed app's certificates, and of a higher version code. What cannot be
 * read is refused.
 */
fun vet(apk: Identity?, installed: Identity?): String? = when {
    apk == null || installed == null -> NOT_BOBINE
    apk.packageName != BOBINE || installed.packageName != BOBINE -> NOT_BOBINE
    apk.signers.isEmpty() || apk.signers != installed.signers -> NOT_BOBINE
    apk.versionCode <= installed.versionCode -> NOT_NEWER
    else -> null
}

class AndroidPackages(private val context: Context) : Packages {
    private val manager: PackageManager get() = context.packageManager

    override fun installed(): Identity? = runCatching {
        identity(manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES))
    }.getOrNull()

    // GET_SIGNATURES too: Android 10 (the app's minSdk) fills an APK's `signingInfo` only when it
    // is asked as well; alone, every update would be refused there as unsigned.
    @Suppress("DEPRECATION")
    override fun archive(apk: File): Identity? = runCatching {
        manager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)?.let(::identity)
    }.getOrNull()

    override fun canInstall(): Boolean = manager.canRequestPackageInstalls()
}

/** The certificates that sign the APK's contents now, as SHA-256; none when Android gives none. */
internal fun identity(info: PackageInfo): Identity? {
    val signers = info.signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: return null
    val name = info.packageName ?: return null
    return Identity(name, info.longVersionCode, signers.map { sha256(it.toByteArray()) }.toSet())
}

private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { String.format(Locale.ROOT, "%02x", it) }

// The installation.

/** Android's installer, which asks the viewer; the tests use a fake. */
interface Installer {
    /**
     * Whether its sessions ask Android for no window (Android 12 and later, #328): Android may still
     * ask for one, and the app closes as it installs.
     */
    val quiet: Boolean get() = false

    /** Hands a checked APK to a new session; its id. */
    fun install(apk: File): Int

    /** The session [id] is given up: nothing of it is installed. */
    fun abandon(id: Int)

    /** Every session the app left, given up: a start's. */
    fun abandonAll()
}

enum class InstallOutcome { Installed, Cancelled, Failed }

/** A `PackageInstaller` session: the result reaches [InstallStatus]. */
class SessionInstaller(private val context: Context) : Installer {
    override val quiet: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    override fun install(apk: File): Int {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(apk.length())
        quietly(params)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("bobine.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = Intent(context, InstallStatus::class.java).setPackage(context.packageName)
                // Mutable: the installer adds the status to it.
                val pending = PendingIntent.getBroadcast(context, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
        return id
    }

    override fun abandon(id: Int) {
        runCatching { context.packageManager.packageInstaller.abandonSession(id) }
    }

    override fun abandonAll() {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
    }
}

/**
 * [params] ask for no window, from Android 12: Android then asks nothing of an app that updates
 * itself, holds `UPDATE_PACKAGES_WITHOUT_USER_ACTION` and targets a recent API. Whether it was asked.
 */
internal fun quietly(params: PackageInstaller.SessionParams): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
    return true
}

/** What the installer says: it asks the viewer (its page is opened), or it is over. */
class InstallStatus : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmation(intent) ?: return Updates.outcome(session, InstallOutcome.Failed)
                // Opened by the activity in front, in Bobine's task: in a task of its own, a page
                // left behind by an earlier installation could keep the next one from showing.
                Updates.asks(session) { Updates.open(confirm) }
            }
            PackageInstaller.STATUS_SUCCESS -> Updates.outcome(session, InstallOutcome.Installed)
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updates.outcome(session, InstallOutcome.Cancelled)
            else -> Updates.outcome(session, InstallOutcome.Failed)
        }
    }

    private fun confirmation(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        }
}

// What the app keeps.

/**
 * When the app last looked, the version whose card was hidden, the last release found, and whether
 * the phone gets the betas.
 */
class UpdateMemory(private val preferences: SharedPreferences) {
    var lastCheck: Long?
        get() = if (preferences.contains(LAST_CHECK)) preferences.getLong(LAST_CHECK, 0) else null
        set(value) {
            preferences.edit().apply { if (value == null) remove(LAST_CHECK) else putLong(LAST_CHECK, value) }.apply()
        }

    var dismissed: AppVersion?
        get() = preferences.getString(DISMISSED, null)?.let(AppVersion::parse)
        set(value) {
            preferences.edit().putString(DISMISSED, value?.toString()).apply()
        }

    var offer: Release?
        get() {
            val version = preferences.getString(OFFER, null)?.let(AppVersion::parse) ?: return null
            val url = preferences.getString(OFFER_URL, null) ?: return null
            return Release(version, Asset(url, preferences.getLong(OFFER_SIZE, 0)))
        }
        set(value) {
            preferences.edit()
                .putString(OFFER, value?.version?.toString())
                .putString(OFFER_URL, value?.apk?.url)
                .putLong(OFFER_SIZE, value?.apk?.size ?: 0)
                .apply()
        }

    /**
     * The version the card handed to Android's installer, kept before the commit: the next version
     * reads it once it was put in place (#328). Written at once, as Android kills the app.
     */
    var replacing: AppVersion?
        get() = preferences.getString(REPLACING, null)?.let(AppVersion::parse)
        set(value) {
            preferences.edit().apply { if (value == null) remove(REPLACING) else putString(REPLACING, value.toString()) }.commit()
        }

    /** The Settings' Get the betas (#387); none until a beta's start or the viewer's answer. */
    var betas: Boolean?
        get() = if (preferences.contains(BETAS)) preferences.getBoolean(BETAS, false) else null
        set(value) {
            preferences.edit().apply { if (value == null) remove(BETAS) else putBoolean(BETAS, value) }.apply()
        }

    companion object {
        const val NAME = "update"
        private const val REPLACING = "replacing"
        private const val LAST_CHECK = "last-check"
        private const val DISMISSED = "dismissed"
        private const val OFFER = "offer"
        private const val OFFER_URL = "offer-url"
        private const val OFFER_SIZE = "offer-size"
        private const val BETAS = "betas"
    }
}

// What the card shows.

sealed interface UpdateState {
    data object Hidden : UpdateState

    /** Asked: the app looks. */
    data object Checking : UpdateState

    /** Asked, and nothing newer. */
    data class UpToDate(val installed: AppVersion) : UpdateState

    /** Asked, and GitHub could not be read. */
    data class CheckFailed(val why: String) : UpdateState

    data class Offered(val release: Release) : UpdateState

    /** Android asks once to allow Bobine to install apps: the card says so before its page. */
    data class Permission(val release: Release) : UpdateState

    data class Downloading(val release: Release) : UpdateState

    data class Failed(val release: Release, val why: String) : UpdateState

    /** The file failed a check: deleted, nothing installed. */
    data class Refused(val release: Release, val why: String) : UpdateState

    /** Downloaded and checked, it waits for the film playing to be closed: installing closes the app. */
    data class Waiting(val release: Release) : UpdateState

    /**
     * Android's installer has it; [asks]: its page asks the viewer, Continue opens it again; [why]
     * the page could not open; [quiet]: the session asked for no window, the app closes.
     */
    data class Installing(val release: Release, val asks: Boolean = false, val why: String? = null, val quiet: Boolean = false) : UpdateState
}

val UpdateState.release: Release?
    get() = when (this) {
        is UpdateState.Offered -> release
        is UpdateState.Permission -> release
        is UpdateState.Downloading -> release
        is UpdateState.Failed -> release
        is UpdateState.Refused -> release
        is UpdateState.Waiting -> release
        is UpdateState.Installing -> release
        else -> null
    }

// The strip's lines: why, in a few words (#343).
const val DOWNLOAD_CUT = "It stopped before its end"
const val ASKS_TO_CONFIRM = "Android asks you to confirm"
const val CLOSES_TO_UPDATE = "Bobine closes to update"
const val WAITS_FOR_THE_FILM = "Once the film is closed"
const val GITHUB_UNREACHABLE = "GitHub could not be reached"
const val NOT_INSTALLED = "Android did not install it"
const val GONE = "This version is no longer there"
const val WINDOW_UNOPENED = "Android's window could not open"

/**
 * The update of a build of [installed]: a look at a start (at most once in [CHECK_EVERY_MS]) or
 * when asked, the card's state, the download, the checks and the installation. [folder] is where
 * the APK is kept, emptied at each start.
 */
class UpdateModel(
    private val installed: AppVersion,
    private val github: GitHub,
    private val packages: Packages,
    private val installer: Installer,
    private val memory: UpdateMemory,
    private val folder: File,
    private val scope: CoroutineScope,
    private val io: CoroutineContext = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var state by mutableStateOf<UpdateState>(UpdateState.Hidden)
        private set

    /** How much of the APK came, 0 to 1, while it downloads. */
    var progress by mutableFloatStateOf(0f)
        private set

    /**
     * Whether the betas are offered as well as the releases (#387): never answered, a beta gets
     * them and a release does not.
     */
    var betas by mutableStateOf(memory.betas ?: !installed.stable)
        private set

    private var job: Job? = null

    /** Each look its number: one that a later look, or the switch, replaced shows nothing. */
    private var looks = 0

    /** The look under way: whether it was asked; none when none is. */
    private var looking: Boolean? = null

    /** The installer's session of the APK, its page, and the APK. */
    private var session: Int? = null
    private var confirm: (() -> Unit)? = null
    private var apk: File? = null

    /** Whether the app is in front, as its activity's lifecycle says ([resumed], [paused]). */
    private var inFront = false

    /** The installer's page asked while the app was not in front, which Android blocks: opened back in the app. */
    private var blocked = false

    /** The installer's words that came before the session's number: matched once it is known. */
    private val early = mutableListOf<Pair<Int, () -> Unit>>()

    /** Each download its own file: one cut that ends late never removes the next one's. */
    private var attempt = 0

    /** A start: the APK and the installer's sessions of the last one go, and the app looks when it is due. */
    fun start() {
        // A beta keeps its answer on the phone: the release that replaces it still gets the betas.
        if (memory.betas == null && !installed.stable) memory.betas = true
        job = scope.launch {
            withContext(io) {
                forget()
                runCatching { installer.abandonAll() }
                // Killed while Android installed, and this version is still here: it was not installed.
                if (memory.replacing.let { it != null && it != installed }) memory.replacing = null
            }
            if (due(memory.lastCheck, now())) {
                look(asked = false)
            } else {
                remembered()?.let { state = UpdateState.Offered(it) }
            }
        }
    }

    /** The release found by the last look, when it is still to be offered. */
    private fun remembered(): Release? = memory.offer?.takeIf { offers(installed, it.version, betas) && !hidden(it) }

    /** "Check now": a look whatever the time, the card saying what it found. */
    fun check() {
        if (state is UpdateState.Downloading) return
        giveUp()
        job?.cancel()
        state = UpdateState.Checking
        job = scope.launch { look(asked = true) }
    }

    private suspend fun look(asked: Boolean) {
        val mine = ++looks
        val wanted = betas
        looking = asked
        try {
            memory.lastCheck = now()
            val found = try {
                withContext(io) { github.newest(installed, wanted) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine != looks || wanted != betas) return
                if (asked) {
                    state = UpdateState.CheckFailed(GITHUB_UNREACHABLE)
                } else {
                    // No network at a start: what was found before is still offered.
                    remembered()?.let { state = UpdateState.Offered(it) }
                }
                return
            }
            // The switch moved while it looked: the look that move started decides.
            if (mine != looks || wanted != betas) return
            memory.offer = found
            state = when {
                found != null && (asked || !hidden(found)) -> UpdateState.Offered(found)
                asked -> UpdateState.UpToDate(installed)
                else -> UpdateState.Hidden
            }
        } finally {
            if (mine == looks) looking = null
        }
    }

    /**
     * Get the betas turned [on] or off, kept at once. On, it looks now and the card says what it
     * found, as Check for updates. Off, a beta shown goes, and the release out, if any, is offered.
     * An update on its way (downloading, ready, installing) goes on: the answer applies from the
     * next look.
     */
    fun changeBetas(on: Boolean) {
        if (on == betas) return
        memory.betas = on
        betas = on
        if (state is UpdateState.Downloading || state is UpdateState.Waiting || state is UpdateState.Installing) return
        if (on) {
            check()
            return
        }
        val under = looking
        val refused = state.release?.let { !offers(installed, it.version, on) } ?: false
        if (under == null && !refused) return
        if (refused) state = UpdateState.Hidden
        // A look under way is made again with this answer, asked as it was.
        job?.cancel()
        job = scope.launch { look(asked = under ?: false) }
    }

    private fun hidden(release: Release): Boolean = memory.dismissed?.let { release.version <= it } ?: false

    /** Update, or Try again: the permission, the download, the checks, then Android's installer. */
    fun update() {
        val release = state.release ?: return
        if (state is UpdateState.Downloading || state is UpdateState.Waiting || state is UpdateState.Installing) return
        if (!packages.canInstall()) {
            state = UpdateState.Permission(release)
            return
        }
        progress = 0f
        state = UpdateState.Downloading(release)
        val file = File(folder, "bobine-${release.version}-${++attempt}.apk")
        job = scope.launch {
            val apk = try {
                withContext(io) {
                    github.download(release, file) { done ->
                        ensureActive()
                        // Each whole percent the card shows, and no more: a last small read still counts.
                        if ((done * 100).toInt() != (progress * 100).toInt() || done >= 1f) progress = done
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: NotTheRelease) {
                state = UpdateState.Refused(release, NOT_BOBINE)
                return@launch
            } catch (e: Gone) {
                // An old beta pruned: the newest one is looked for, and the update goes on with it.
                memory.offer = null
                look(asked = false)
                val newer = state.release?.version?.let { it > release.version } ?: false
                if (newer) update() else state = UpdateState.Refused(release, GONE)
                return@launch
            } catch (e: Exception) {
                state = UpdateState.Failed(release, DOWNLOAD_CUT)
                return@launch
            }
            val why = withContext(io) { vet(packages.archive(apk), packages.installed()) }
            if (why != null) {
                withContext(io) { apk.delete() }
                state = UpdateState.Refused(release, why)
                return@launch
            }
            this@UpdateModel.apk = apk
            if (filmOpen) {
                // Installing closes the app: the film goes on, and it installs once closed.
                state = UpdateState.Waiting(release)
                return@launch
            }
            hand(release, apk)
        }
    }

    /** The checked [apk] to Android's installer, the version marked first: the next one is told. */
    private suspend fun hand(release: Release, apk: File) {
        state = UpdateState.Installing(release, quiet = installer.quiet)
        val id = try {
            withContext(io) {
                memory.replacing = release.version
                installer.install(apk)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            giveUp()
            state = UpdateState.Failed(release, NOT_INSTALLED)
            return
        }
        session = id
        val words = early.filter { it.first == id }
        early.clear()
        words.forEach { it.second() }
    }

    /** Whether a film is open: the update downloaded meanwhile waits for it to be closed, and the Home's strip hides. */
    var filmOpen by mutableStateOf(false)
        private set

    /** A film opened ([open]) or closed; closed, the update that waited for it goes to the installer. */
    fun watching(open: Boolean) {
        filmOpen = open
        val waiting = state as? UpdateState.Waiting ?: return
        val apk = apk ?: return
        if (!open) job = scope.launch { hand(waiting.release, apk) }
    }

    /**
     * Whether the installer's word about [id] is about this installation's session; one that comes
     * before the session's number is known is kept, and [later] runs it once it is.
     */
    private fun ours(id: Int, later: () -> Unit): Boolean {
        if (state !is UpdateState.Installing) return false
        if (session == null) {
            early += id to later
            return false
        }
        return session == id
    }

    /**
     * The installer's page for the session [id], which [open] opens: at once in front; asked in
     * the background, where Android blocks it, once the app is back.
     */
    fun asks(id: Int, open: () -> Unit) {
        if (!ours(id) { asks(id, open) }) return
        val installing = state as? UpdateState.Installing ?: return
        confirm = open
        state = installing.copy(asks = true)
        if (inFront) show() else blocked = true
    }

    /** Continue: the installer's page again, left, or never shown. */
    fun proceed() {
        blocked = false
        show()
    }

    /** The installer's page opened; when it cannot be, the card says so and Continue tries again. */
    private fun show() {
        val installing = state as? UpdateState.Installing ?: return
        val open = confirm ?: return
        state = try {
            open()
            installing.copy(why = null)
        } catch (e: Exception) {
            installing.copy(why = WINDOW_UNOPENED)
        }
    }

    /**
     * Back in front: from Android's page that allows installing apps, the update goes on; the
     * installer's page blocked in the background opens, once. A page that showed is never opened
     * again by itself: Update pressed in it, Android installs, and its word comes.
     */
    fun resumed() {
        inFront = true
        if (state is UpdateState.Permission && packages.canInstall()) update()
        if (blocked) {
            blocked = false
            show()
        }
    }

    /** The app left the front. */
    fun paused() {
        inFront = false
    }

    /** What Android's installer said of the session [id]; another session's word is not ours. */
    fun outcome(id: Int, outcome: InstallOutcome) {
        val release = (state as? UpdateState.Installing)?.release ?: return
        if (!ours(id) { outcome(id, outcome) }) return
        session = null
        // Installed, the mark is the next version's to read.
        giveUp(marked = outcome == InstallOutcome.Installed)
        forget()
        state = when (outcome) {
            InstallOutcome.Installed -> UpdateState.Hidden
            InstallOutcome.Cancelled -> UpdateState.Offered(release)
            InstallOutcome.Failed -> UpdateState.Failed(release, NOT_INSTALLED)
        }
    }

    /** The cross: the card hides until the next version, an installation under way given up. */
    fun dismiss() {
        job?.cancel()
        giveUp()
        state.release?.let { memory.dismissed = it.version }
        state = UpdateState.Hidden
    }

    /** The installer's session given up and the APK removed: nothing of it is left, [marked] aside. */
    private fun giveUp(marked: Boolean = false) {
        session?.let { runCatching { installer.abandon(it) } }
        session = null
        confirm = null
        blocked = false
        early.clear()
        apk?.delete()
        apk = null
        if (!marked && memory.replacing != null) memory.replacing = null
    }

    private fun forget() {
        folder.listFiles()?.forEach { it.delete() }
    }
}

/**
 * The update of this process: none for a debug build, an emulator, an alpha or a local build,
 * which never look. Made, and started, by the first screen that asks for it.
 */
object Updates {
    private var model: UpdateModel? = null

    /** The app's activity while it is in front: it opens the installer's page. */
    private var front: Activity? = null

    /** Whether a film is open, as the app shows it. */
    private var watching = false

    @Synchronized
    fun model(context: Context): UpdateModel? {
        model?.let { return it }
        val app = context.applicationContext
        val installed = lookingVersion(app) ?: return null
        return UpdateModel(
            installed,
            GitHub(HttpsWeb, "Bobine/$installed"),
            AndroidPackages(app),
            SessionInstaller(app),
            UpdateMemory(app.getSharedPreferences(UpdateMemory.NAME, Context.MODE_PRIVATE)),
            File(app.cacheDir, FOLDER),
            CoroutineScope(SupervisorJob() + Dispatchers.Main),
        ).also {
            model = it
            it.start()
            if (front != null) it.resumed()
            if (watching) it.watching(true)
        }
    }

    /** The emulator's tests' own [model]: their builds never look. */
    @Synchronized
    internal fun given(model: UpdateModel?) {
        this.model = model
    }

    /** A film opened ([open]) or closed in the app: an update waits for it to be closed. */
    @Synchronized
    fun watching(open: Boolean) {
        watching = open
        model?.watching(open)
    }

    /** Tells the update when [activity] comes to the front and leaves it. */
    fun follow(activity: Activity) = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> {
                front = activity
                model?.resumed()
            }
            Lifecycle.Event.ON_PAUSE -> {
                front = null
                model?.paused()
            }
            else -> {}
        }
    }

    /** The installer's [page], from the activity in front. */
    fun open(page: Intent) = openFrom(front, page)

    fun asks(session: Int, open: () -> Unit) {
        model?.asks(session, open)
    }

    fun outcome(session: Int, outcome: InstallOutcome) {
        model?.outcome(session, outcome)
    }

    /** The folder of the app's cache that holds the APK. */
    const val FOLDER = "update"
}

/** Opens the installer's [page] from [activity], in the app's task; none in front, it says so. */
internal fun openFrom(activity: Activity?, page: Intent) {
    (activity ?: throw IllegalStateException("no activity in front")).startActivity(page)
}

/** The version of this build when it looks for its next one: a release or a beta, signed for release, on a phone. */
internal fun lookingVersion(context: Context): AppVersion? {
    if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return null
    if (emulator()) return null
    val name = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: return null
    return AppVersion.parse(name)?.takeIf { it.looks }
}

private fun emulator(): Boolean =
    Build.HARDWARE in setOf("goldfish", "ranchu") || Build.FINGERPRINT.startsWith("generic") || Build.PRODUCT.startsWith("sdk")

// The way back (#328).

/**
 * Android put a new version in place of this one (`MY_PACKAGE_REPLACED`), in the new version's
 * process: when it was the card's, it says so.
 */
class Replaced : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val name = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        UpdatedNotice.replaced(context, name)
    }
}

/**
 * One quiet notification, "Bobine is up to date", in a channel of its own ("Updates"), when the
 * version now [installed] is the one the card handed to Android's installer. The card's mark is
 * used once; nothing is shown when notifications are not allowed, which is never asked here.
 */
object UpdatedNotice {
    const val CHANNEL = "updates"
    const val ID = 328
    const val TITLE = "Bobine is up to date"

    fun replaced(context: Context, installed: String?) {
        val memory = UpdateMemory(context.getSharedPreferences(UpdateMemory.NAME, Context.MODE_PRIVATE))
        val marked = memory.replacing ?: return
        memory.replacing = null
        val version = installed?.let(AppVersion::parse) ?: return
        if (version != marked || !allowed(context)) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Updates", NotificationManager.IMPORTANCE_LOW))
        val open = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.mark)
            .setContentTitle(TITLE)
            .setContentText("Version $version")
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        manager.notify(ID, notification)
    }

    private fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

// The strip (#343).

/** The room the Home's list leaves at its bottom for the strip floating over it: none while it is hidden. */
internal val LocalUpdateRoom = compositionLocalOf { 0.dp }

/** The states the Home's strip shows: an update to have, on its way. Looking, and what it found, are the Settings'. */
internal fun onHome(state: UpdateState): Boolean =
    state.release != null

/** The room under the Home's list for the strip of [height] when it is [shown]: its height and its gap above the bar. */
internal fun updateRoom(shown: Boolean, height: Dp): Dp = if (shown) height + STRIP_GAP else 0.dp

/**
 * The pages, the strip floating over them above the bottom bar while the Home is the page shown
 * ([home]) and no film is open; the Home's list is given its room ([LocalUpdateRoom]) meanwhile.
 * Nothing when this build never looks for its next version.
 */
@Composable
internal fun BoxScope.UnderUpdate(home: Boolean, pages: @Composable () -> Unit) {
    val context = LocalContext.current
    val model = remember { Updates.model(context) }
    val shown = model != null && home && !model.filmOpen && onHome(model.state)
    var height by remember { mutableStateOf(0.dp) }
    CompositionLocalProvider(LocalUpdateRoom provides updateRoom(shown, height)) { pages() }
    if (model == null) return
    val density = LocalDensity.current
    // What the strip showed last, while it slides away.
    val last = remember { arrayOf<UpdateState>(UpdateState.Hidden) }
    if (shown) last[0] = model.state
    AnimatedVisibility(
        shown,
        modifier = Modifier.align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(STRIP_GAP)
            .widthIn(max = 420.dp)
            .fillMaxWidth(),
        enter = slideInVertically(tween(300, easing = LinearOutSlowInEasing)) { it * 2 } + fadeIn(tween(200)),
        exit = slideOutVertically(tween(300, easing = LinearOutSlowInEasing)) { it * 2 } + fadeOut(tween(200)),
    ) {
        UpdateRow(
            last[0],
            model,
            Modifier.shadow(12.dp, strip, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(strip).background(StripGround)
                .onSizeChanged { height = with(density) { it.height.toDp() } }
                .testTag("update-strip"),
        )
    }
}

/** The update's row in the Settings, in the page: it opens and closes in place. */
@Composable
fun UpdateCard(model: UpdateModel, modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(0.dp)) {
    val state = model.state
    // What the row showed last, while it folds away.
    val last = remember { arrayOf<UpdateState>(UpdateState.Hidden) }
    if (state !is UpdateState.Hidden) last[0] = state
    AnimatedVisibility(
        state !is UpdateState.Hidden,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        // Inside: hidden, the row takes no room.
        UpdateRow(last[0], model, Modifier.padding(padding).fillMaxWidth().clip(strip).background(StripGround))
    }
}

/**
 * One line: the mark, which is the progress; the title and its line; the button; the cross. At the
 * largest font sizes the button goes under the text rather than squeezing it.
 */
@Composable
private fun UpdateRow(state: UpdateState, model: UpdateModel, modifier: Modifier) {
    val context = LocalContext.current
    val onAction = {
        when (state) {
            is UpdateState.Permission -> runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                )
            }
            is UpdateState.CheckFailed -> model.check()
            is UpdateState.Installing -> model.proceed()
            else -> model.update()
        }
        Unit
    }
    val action = updateAction(state)
    val cross = dismissable(state)
    val stacked = LocalDensity.current.fontScale >= STACKED_FONT
    // The mark moves while it downloads and installs, its time read in the drawing only; never
    // with the animations off.
    val moving = moves(state, StartLogo.animations())
    val clock = reelSeconds(moving)
    Column(modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = if (cross) 4.dp else 14.dp).testTag("update")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Reel({ stripPose(state, model.progress, clock.floatValue.takeIf { moving }) }, 34.dp, Modifier.testTag("update-mark"))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    updateTitle(state),
                    color = Cream,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    // Said once as each state comes: never at each percent.
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("update-title"),
                )
                UpdateLine(state) { model.progress }
            }
            if (action != null && !stacked) {
                Spacer(Modifier.width(12.dp))
                UpdateButton(action, onAction)
            }
            if (cross) {
                IconButton(onClick = model::dismiss, modifier = Modifier.size(width = 36.dp, height = 40.dp).testTag("update-dismiss")) {
                    Icon(Cross, contentDescription = "Hide", tint = Muted, modifier = Modifier.size(14.dp))
                }
            }
        }
        if (action != null && stacked) {
            UpdateButton(action, onAction, Modifier.padding(start = 46.dp, top = 8.dp))
        }
    }
}

/** The title's line: the percent read here alone, so that it recomposes this line and nothing else. */
@Composable
private fun UpdateLine(state: UpdateState, progress: () -> Float) {
    updateLine(state, progress())?.let { (text, danger) ->
        Text(
            text,
            color = if (danger) Danger else Muted,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp).testTag("update-line"),
        )
    }
}

@Composable
private fun UpdateButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        modifier = modifier.height(36.dp).testTag("update-action"),
        colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Ink),
        contentPadding = PaddingValues(horizontal = 15.dp),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** A version as the viewer reads it: `0.3.0-beta.96` is `0.3.0 beta 96`. */
internal fun shown(version: AppVersion): String =
    listOf("${version.major}.${version.minor}.${version.patch}").plus(version.pre).joinToString(" ")

internal fun updateTitle(state: UpdateState): String = when (state) {
    UpdateState.Hidden, UpdateState.Checking -> "Looking for a new version"
    is UpdateState.UpToDate -> "Bobine is up to date"
    is UpdateState.CheckFailed -> "Could not look for a new version"
    is UpdateState.Offered, is UpdateState.Permission -> "New version"
    is UpdateState.Downloading -> "Downloading"
    is UpdateState.Waiting -> "Ready to install"
    is UpdateState.Installing -> "Installing"
    is UpdateState.Failed -> if (state.why == DOWNLOAD_CUT) "Download cut" else "Not installed"
    is UpdateState.Refused -> "Not installed"
}

/** The title's line, and whether it says something went wrong. */
internal fun updateLine(state: UpdateState, progress: Float): Pair<String, Boolean>? = when (state) {
    is UpdateState.UpToDate -> shown(state.installed) to false
    is UpdateState.CheckFailed -> state.why to true
    is UpdateState.Offered -> shown(state.release.version) to false
    is UpdateState.Permission -> "Android asks once to allow it" to false
    is UpdateState.Downloading -> "${(progress * 100).toInt()}%" to false
    is UpdateState.Waiting -> WAITS_FOR_THE_FILM to false
    is UpdateState.Installing -> state.why?.let { it to true } ?: ((if (state.quiet && !state.asks) CLOSES_TO_UPDATE else ASKS_TO_CONFIRM) to false)
    is UpdateState.Failed -> state.why to true
    is UpdateState.Refused -> state.why to true
    else -> null
}

internal fun updateAction(state: UpdateState): String? = when (state) {
    is UpdateState.Offered -> "Update"
    is UpdateState.Permission -> "Allow"
    is UpdateState.Failed, is UpdateState.CheckFailed -> "Try again"
    is UpdateState.Installing -> if (state.asks) "Continue" else null
    else -> null
}

/** Whether the cross shows: never while the update is on its way, nor while it looks. */
internal fun dismissable(state: UpdateState): Boolean = when (state) {
    UpdateState.Hidden, UpdateState.Checking, is UpdateState.Downloading, is UpdateState.Waiting, is UpdateState.Installing -> false
    else -> true
}

/**
 * The mark at [seconds] of its movement (none: still, the phone's animations off): as it is when
 * offered; the real progress while it downloads, the holes going round notch by notch; winding
 * while it installs; whole, still, while it waits for the film; where it stopped when cut.
 */
internal fun stripPose(state: UpdateState, progress: Float, seconds: Float?): ReelPose {
    val done = progress.coerceIn(0f, 1f)
    return when (state) {
        is UpdateState.Downloading -> seconds?.let { progressPose(it, done) } ?: ReelPose(sweep = 360f * done)
        is UpdateState.Installing -> seconds?.let { waitingPose(it) } ?: ReelPose()
        is UpdateState.Waiting -> ReelPose(sweep = 360f)
        is UpdateState.Failed -> ReelPose(sweep = 360f * done)
        else -> ReelPose()
    }
}

/** Whether the mark moves: while it downloads or installs, and only with the phone's [animations] on. */
internal fun moves(state: UpdateState, animations: Boolean): Boolean =
    animations && (state is UpdateState.Downloading || state is UpdateState.Installing)

/** The strip's gap to the sides and to the bottom bar. */
private val STRIP_GAP = 10.dp

/** From this font scale on, the button goes under the text. */
private const val STACKED_FONT = 1.5f

private val strip = RoundedCornerShape(16.dp)

/** A little lighter than `Raised`. */
private val StripGround = Color(0xFF2B2721)

/** The cross that hides the strip. */
private val Cross: ImageVector = ImageVector.Builder("cross", 24.dp, 24.dp, 24f, 24f).apply {
    addPath(
        pathData = addPathNodes("M5.6 4.2L12 10.6l6.4-6.4 1.4 1.4-6.4 6.4 6.4 6.4-1.4 1.4-6.4-6.4-6.4 6.4-1.4-1.4 6.4-6.4-6.4-6.4z"),
        fill = SolidColor(Color.Black),
    )
}.build()
