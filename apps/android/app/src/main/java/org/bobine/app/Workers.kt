package org.bobine.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.bobine.core.CoreException
import org.bobine.core.DownloadState
import org.bobine.core.Downloads
import org.bobine.core.RunEnd
import org.bobine.core.Stop

/**
 * The downloads run by WorkManager, one at a time, on an unmetered network only (Wi-Fi) unless the
 * settings say any network ([wifiOnly]), so a 20 GB film never goes over mobile data unasked: when
 * the system stops the work (the Wi-Fi is gone, a time limit), the transfer stops with it. The work
 * outlives the app: killed, it starts again and the core resumes the file from its last byte. A
 * network loss is a retry, which waits for the network again.
 */
object Downloading {
    const val WORK = "downloads"

    /** The preferences that hold [wifiOnly]. */
    const val PREFS = "downloads"
    private const val WIFI_ONLY = "wifi-only"

    /** Whether the downloads wait for Wi-Fi: "Only on Wi-Fi" of the settings, on at first. */
    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean(WIFI_ONLY, true)

    /**
     * Keeps "Only on Wi-Fi" and makes the queue follow it at once. Turned off, a queue that waited
     * for Wi-Fi starts on any network. Turned on, a download running stops, its part kept, and the
     * queue waits for Wi-Fi: replaced, the work is stopped as the system stops it.
     */
    suspend fun setWifiOnly(context: Context, on: Boolean, downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO) {
        withContext(io) { prefs(context).edit().putBoolean(WIFI_ONLY, on).commit() }
        if (!queued(downloads, io)) return
        if (on) {
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request(context))
        } else {
            start(context)
        }
    }

    /** Runs the queue once its network is there: after a download is queued or resumed. */
    fun start(context: Context) {
        WorkManager.getInstance(context).startOnce(WORK, request(context))
    }

    private fun request(context: Context): OneTimeWorkRequest {
        val network = if (wifiOnly(context)) NetworkType.UNMETERED else NetworkType.CONNECTED
        return OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Runs the queue when a download in it waits: at each signed-in start and after a sign-in, so
     * a queue whose work ended (signed out, a session not found in time) starts again.
     */
    suspend fun startIfQueued(context: Context, downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO) {
        if (queued(downloads, io)) start(context)
    }

    /** Whether a download waits in the queue or runs. */
    private suspend fun queued(downloads: Downloads, io: CoroutineDispatcher): Boolean = runCatching {
        withContext(io) { downloads.page().rows.any { it.state == DownloadState.Queued || it.state == DownloadState.Downloading } }
    }.getOrDefault(false)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Stops the queue, signing out: the download running stays queued, its part kept. */
    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }
}

/**
 * Enqueues [request] as the work [name]. A work that only waits (for its network, or for a retry up
 * to hours away) is replaced, so a new download or play never waits behind it; one running gets it
 * appended, so what was just queued runs once it ends.
 */
internal fun WorkManager.startOnce(name: String, request: OneTimeWorkRequest) {
    val infos = getWorkInfosForUniqueWork(name)
    infos.addListener(
        {
            val running = runCatching { infos.get() }.getOrDefault(emptyList()).any { it.state == WorkInfo.State.RUNNING }
            enqueueUniqueWork(name, if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
        },
        { it.run() },
    )
}

/**
 * The offline plays sent to the server once a network is there, even with the app closed: at each
 * start, and after a play made with no server.
 */
object Syncing {
    const val WORK = "sync"

    fun start(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).startOnce(WORK, request)
    }
}

/**
 * Starts the sync when the app goes to the background: a film left in the middle, the app swiped
 * away or killed, its play reaches the server once a network is there, without the app opened again.
 */
class SyncOnLeaving(private val context: Context) : DefaultLifecycleObserver {
    override fun onStop(owner: LifecycleOwner) = Syncing.start(context)
}

class DownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = coroutineScope {
        val downloads = withContext(Dispatchers.IO) { Phone.downloads(applicationContext) }
        val notices = DownloadNotices(applicationContext)
        runCatching { setForeground(notices.foreground(null)) }
        val stop = Stop()
        val running = async(Dispatchers.IO) { runCatching { downloads.run(stop) } }
        try {
            follow(downloads, notices, running)
        } finally {
            // Stopped by the system (Wi-Fi gone, a time limit) or cancelled by a sign-out: the
            // transfer, a blocking call, ends now, before the work says it stopped.
            stop.stop()
        }
    }

    private suspend fun follow(
        downloads: Downloads,
        notices: DownloadNotices,
        running: Deferred<kotlin.Result<RunEnd>>,
    ): Result {
        // The notification follows the file that comes, until the queue is done: posted again only
        // when its title or its percent changes, so the system's notification shade is not flooded.
        var shown: Pair<String, Int>? = null
        while (running.isActive) {
            val now = runCatching { downloads.page().rows.firstOrNull { it.state == DownloadState.Downloading } }.getOrNull()
            val said = now?.let { it.title to (it.progress * 100).toInt() }
            if (now != null && said != shown) {
                runCatching { setForeground(notices.foreground(now)) }
                shown = said
            }
            delay(1_000)
        }
        val ended = running.await()
        val failure = ended.exceptionOrNull()
        return when {
            failure == null && ended.getOrNull() == RunEnd.FINISHED -> Result.success()
            // Cut by the network or a failing server, or stopped: what is left runs again.
            failure == null -> Result.retry()
            (failure as? CoreException)?.signedOut == true -> Result.failure()
            else -> {
                Log.i("Bobine", "the downloads stopped: ${failure.javaClass.simpleName}")
                Result.retry()
            }
        }
    }

    override suspend fun getForegroundInfo() = DownloadNotices(applicationContext).foreground(null)
}

class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloads = Phone.downloads(applicationContext)
        val synced = runCatching { downloads.sync() }
        val failure = synced.exceptionOrNull()
        when {
            failure == null && synced.getOrNull() == true -> Result.success()
            failure == null -> Result.retry()
            (failure as? CoreException)?.signedOut == true -> Result.failure()
            else -> Result.retry()
        }
    }
}

/** The notification of the downloads: the title that comes and how much of it, never an address. */
class DownloadNotices(private val context: Context) {
    init {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
    }

    fun foreground(now: org.bobine.core.DownloadRow?): ForegroundInfo {
        val notification = notification(now)
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(ID, notification)
        }
    }

    fun notification(now: org.bobine.core.DownloadRow?): Notification {
        val percent = now?.let { (it.progress * 100).toInt() }
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(now?.title ?: "Downloads")
            .setContentText(percent?.let { "$it%" } ?: "Starting")
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            // A tap opens the Downloads, over the Home (#294).
            .setContentIntent(PendingIntent.getActivity(context, ID, DownloadsTap.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
    }

    companion object {
        const val CHANNEL = "downloads"
        const val ID = 149
    }
}
