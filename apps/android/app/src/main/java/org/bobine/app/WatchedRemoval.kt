package org.bobine.app

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.Downloads

/**
 * Watched downloads that remove themselves (#299): "Remove watched downloads by themselves" of the
 * Settings, off at first; on, a download watched and not played again for [days] goes. The rule is
 * the core's (`bobine_core::downloads::removal`); here, the switch, and WorkManager running it once
 * a day with the app closed and once at each start, on any network or none: what the phone knows
 * counts. Signed out, the core removes nothing.
 */
object WatchedRemoval {
    const val WORK = "watched-removal"

    /** The run of a start, beside the daily one. */
    const val AT_START = "watched-removal-start"

    /** The delays offered, in days. */
    val DAYS = listOf(3, 7, 14, 30)
    const val FIRST_DAYS = 7

    private const val ON = "remove-watched"
    private const val AFTER = "remove-watched-days"

    fun on(context: Context): Boolean = prefs(context).getBoolean(ON, false)

    fun days(context: Context): Int = prefs(context).getInt(AFTER, FIRST_DAYS).takeIf { it in DAYS } ?: FIRST_DAYS

    /** The days a watched download stays after its last play; none with the switch off. */
    fun after(context: Context): Int? = if (on(context)) days(context) else null

    /** Keeps the switch: on, the daily run is scheduled; off, cancelled. */
    fun turn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(ON, on).commit()
        if (on) schedule(context) else stop(context)
    }

    fun choose(context: Context, days: Int) {
        prefs(context).edit().putInt(AFTER, days).commit()
    }

    /** Once a day with the app closed: a start keeps the run already planned. */
    fun schedule(context: Context) {
        // The first in a day: the start's run, or the switch's yes, did today's.
        val request = PeriodicWorkRequestBuilder<WatchedRemovalWorker>(1, TimeUnit.DAYS).setInitialDelay(1, TimeUnit.DAYS).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** At a start, the switch on: a run now, and the daily one kept planned. */
    fun atStart(context: Context) {
        if (!on(context)) return
        schedule(context)
        val request = OneTimeWorkRequestBuilder<WatchedRemovalWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork(AT_START, ExistingWorkPolicy.KEEP, request)
    }

    fun stop(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
    }

    /**
     * One run: the server told the offline plays and heard first, when it answers, then the
     * watched downloads past their days removed. Off: nothing, not even asked. How many went.
     */
    suspend fun run(context: Context, downloads: Downloads, io: CoroutineDispatcher = Dispatchers.IO): Int {
        val days = after(context) ?: return 0
        return withContext(io) {
            runCatching { downloads.sync() }
            runCatching { downloads.removeWatched(days) }.getOrDefault(0)
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(Downloading.PREFS, Context.MODE_PRIVATE)
}

/** A run of [WatchedRemoval], with the downloads of the process: the activity's, or made now. */
class WatchedRemovalWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val downloads = withContext(Dispatchers.IO) { Phone.downloads(applicationContext) }
        WatchedRemoval.run(applicationContext, downloads)
        return Result.success()
    }
}

/** What the Downloads page says of a watched download that goes in [days]. */
fun removedIn(days: Int): String = when (days) {
    0 -> "Removed today"
    1 -> "Removed tomorrow"
    else -> "Removed in $days days"
}

/** How many of [leaving] (each download's days left) go at once: the switch's question. */
fun goingNow(leaving: Map<String, Int>): Int = leaving.values.count { it == 0 }

/** What turning the switch on asks: how many go now, and what it does from then on. */
fun turnOnQuestion(now: Int): String = when (now) {
    0 -> "No watched download is removed now."
    1 -> "1 watched download is removed now."
    else -> "$now watched downloads are removed now."
}

/** Under the question: what the switch does from then on. */
fun turnOnSays(days: Int): String =
    "A watched download is removed from this phone once nothing has played it for $days days, here or on another device. It can be downloaded again."
