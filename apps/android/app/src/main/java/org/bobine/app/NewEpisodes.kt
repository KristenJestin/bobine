package org.bobine.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.CoreException
import org.bobine.core.EpisodesCheck
import org.bobine.core.NewEpisodes
import org.bobine.core.Picture

/**
 * The phone told when a series the viewer follows gains an episode (#243): the desktop's check, in
 * the core, run by WorkManager every three hours with the app closed, on any network, the battery
 * not low. Signed in, it is scheduled; signed out, or the session ended by the server, cancelled.
 */
object EpisodeChecks {
    const val WORK = "new-episodes"
    const val EVERY_HOURS = 3L

    /** Scheduled once: a start signed in again keeps the checks already planned. */
    fun start(context: Context) {
        val request = PeriodicWorkRequestBuilder<NewEpisodesWorker>(EVERY_HOURS, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }
}

/**
 * One check, with the core of the process ([Phone.core]): the activity's, or one made now with the
 * app closed, whose session the core restores itself (no request). A session gone stops the checks
 * and says nothing; any other failure waits for the next period, which asks again from the same place.
 */
class NewEpisodesWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val core = Phone.core(applicationContext)
        val checked = runCatching { core.checkNewEpisodes() }
        val failure = checked.exceptionOrNull()
        when {
            failure == null -> NewEpisodeNotices(applicationContext).show(checked.getOrThrow()) { picture ->
                runCatching { core.image(picture, NOTICE_POSTER_WIDTH) }.getOrNull()
            }
            (failure as? CoreException)?.signedOut == true -> EpisodeChecks.stop(applicationContext)
        }
        Result.success()
    }
}

/** The width the poster of a notification is asked at, then scaled down to [ICON_PX]. */
const val NOTICE_POSTER_WIDTH = 300

/** The largest side of a notification's poster: what the shade shows of it, and no more kept. */
const val ICON_PX = 256

/**
 * The notifications of new episodes, in a channel of their own ("New episodes", which the viewer
 * can turn off): one per series, grouped, holding the server's names and the poster's pixels only.
 */
class NewEpisodeNotices(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, "New episodes", NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** Shows what [check] told, each series' poster from [poster] (the core's bytes); nothing when it told nothing. */
    fun show(check: EpisodesCheck, poster: (Picture) -> ByteArray?) {
        if (check.gained.isEmpty() || !allowed()) return
        for (gained in check.gained) {
            val icon = gained.poster?.let(poster)?.let(::scaled)
            manager?.notify(gained.series, ID, notification(check.account, gained, icon))
        }
        manager?.notify(SUMMARY, ID, summary())
    }

    fun notification(account: String, gained: NewEpisodes, icon: Bitmap?): Notification =
        NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.mark)
            .setContentTitle(gained.seriesTitle)
            .setContentText(gained.body)
            .setLargeIcon(icon)
            .setGroup(GROUP)
            .setAutoCancel(true)
            .setContentIntent(tap(EpisodesTap(account, gained.series, gained.season)))
            .build()

    private fun summary(): Notification = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.mark)
        .setContentTitle("New episodes")
        .setGroup(GROUP)
        .setGroupSummary(true)
        .setAutoCancel(true)
        .build()

    private fun tap(tap: EpisodesTap): PendingIntent = PendingIntent.getActivity(
        context,
        tap.series.hashCode(),
        tap.intent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun allowed() = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val CHANNEL = "new-episodes"
        const val GROUP = "org.bobine.app.NEW_EPISODES"
        /** Each series' notification is its id under its own tag; the group's summary under this one. */
        const val ID = 243
        const val SUMMARY = "summary"
    }
}

/** [bytes] decoded, their largest side [ICON_PX] at most; none when they are no image. */
fun scaled(bytes: ByteArray): Bitmap? {
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val largest = maxOf(bitmap.width, bitmap.height)
    if (largest <= ICON_PX) return bitmap
    val ratio = ICON_PX.toFloat() / largest
    return Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1), (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
}

/** What a tap on a notification of new episodes opens: [series] on [season], for [account] only. */
data class EpisodesTap(val account: String, val series: String, val season: String) {
    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java)
        .setAction(ACTION)
        .putExtra(ACCOUNT, account)
        .putExtra(SERIES, series)
        .putExtra(SEASON, season)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** The series' page on the season, when [signedIn] is the account it was told to; else nothing of it. */
    fun page(signedIn: String?): Page? = Page.Series(series, season, toNext = true).takeIf { signedIn == account }

    companion object {
        const val ACTION = "org.bobine.app.OPEN_NEW_EPISODES"
        private const val ACCOUNT = "account"
        private const val SERIES = "series"
        private const val SEASON = "season"

        /**
         * The tap the activity is created with: none when the system rebuilds it ([savedInstanceState]),
         * which hands the intent it was started with again.
         */
        fun opening(intent: Intent?, savedInstanceState: Bundle?): EpisodesTap? = if (savedInstanceState != null) null else from(intent)

        fun from(intent: Intent?): EpisodesTap? {
            if (intent?.action != ACTION) return null
            return EpisodesTap(
                intent.getStringExtra(ACCOUNT) ?: return null,
                intent.getStringExtra(SERIES) ?: return null,
                intent.getStringExtra(SEASON) ?: return null,
            )
        }
    }
}

/** What a tap on the downloads' notification opens: the Downloads (#294). */
object DownloadsTap {
    const val ACTION = "org.bobine.app.OPEN_DOWNLOADS"

    fun intent(context: Context): Intent = Intent(context, MainActivity::class.java)
        .setAction(ACTION)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    /** Whether [intent] is the notification's tap. */
    fun opens(intent: Intent?): Boolean = intent?.action == ACTION
}

/**
 * Android 13's permission to notify, asked once: at the first start signed in, unless the
 * downloads' own question was already answered, or the permission is there.
 */
object NotificationQuestion {
    private const val PREFS = "notifications"
    private const val ASKED = "asked"

    fun shouldAsk(context: Context): Boolean = Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)

    /** The question is about to be asked, here or by the Download button: never again at a start. */
    fun asked(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASKED, true).apply()
    }
}
