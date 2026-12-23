package org.bobine.app

import android.content.Context
import android.net.ConnectivityManager

/**
 * Whether the phone's network is metered now: mobile data, or a Wi-Fi marked so (a phone's hotspot).
 * Read when a film starts, for the quality it starts at. The tests use a fake.
 */
fun interface Metered {
    fun now(): Boolean
}

/** Android's own answer (`ConnectivityManager.isActiveNetworkMetered`); no answer counts as metered. */
class PhoneMetered(context: Context) : Metered {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    override fun now(): Boolean = connectivity?.isActiveNetworkMetered ?: true
}

/** The quality a film of the server starts at, in bits per second (null: Original): the one kept for the network it starts on. */
fun startingQuality(prefs: PlayerPrefs, metered: Boolean): Long? = if (metered) prefs.mobileQuality else prefs.wifiQuality

/** `Original`, `8 Mb/s`, as the core says it on the title's line: every cap offered is whole megabits. */
fun qualityLabel(quality: Long?): String = if (quality == null) "Original" else "${quality / 1_000_000} Mb/s"
