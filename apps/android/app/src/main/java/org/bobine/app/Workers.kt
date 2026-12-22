package org.bobine.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.bobine.core.CoreException
import org.bobine.core.DownloadState
import org.bobine.core.RunEnd

/**
 * The downloads run by WorkManager, one at a time, on an unmetered network only (Wi-Fi), so a
 * 20 GB film never goes over mobile data. The work outlives the app: killed, it starts again and
 * the core resumes the file from its last byte. A network loss is a retry, which waits for the
 * network again.
 */
object Downloading {
    const val WORK = "downloads"

    /** Runs the queue once an unmetered network is there: after a download is queued or resumed. */
    fun start(context: Context) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // Appended, not kept: a download queued while the last run ends is not left waiting.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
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
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

class DownloadWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = coroutineScope {
        // The core refused at this start: nothing can be downloaded until the app is opened.
        val downloads = withContext(Dispatchers.IO) { Phone.restored(applicationContext) } ?: return@coroutineScope Result.failure()
        val notices = DownloadNotices(applicationContext)
        runCatching { setForeground(notices.foreground(null)) }
        val running = async(Dispatchers.IO) { runCatching { downloads.run() } }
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
        when {
            failure == null && ended.getOrNull() == RunEnd.WAITING -> Result.retry()
            failure == null -> Result.success()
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
        val downloads = Phone.restored(applicationContext) ?: return@withContext Result.failure()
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
            .build()
    }

    companion object {
        const val CHANNEL = "downloads"
        const val ID = 149
    }
}
