package org.bobine.app

import android.content.SharedPreferences

/** What the player keeps from one film to the next: the fit mode and the subtitles' size. */
interface PlayerPrefs {
    var fitMode: FitMode
    var subtitleScale: Double
    var skipIntros: Boolean
    var playNext: Boolean
}

/** Kept for this run only: a player with nothing to keep, and the tests. */
class MemoryPlayerPrefs : PlayerPrefs {
    override var fitMode = FitMode.Fit
    override var subtitleScale = 1.0
    override var skipIntros = false
    override var playNext = true
}

/** Kept in the app's preferences `player`. */
class SharedPlayerPrefs(private val preferences: SharedPreferences) : PlayerPrefs {
    override var fitMode: FitMode
        get() = FitMode.entries.firstOrNull { it.name == preferences.getString(FIT_MODE, null) } ?: FitMode.Fit
        set(value) = preferences.edit().putString(FIT_MODE, value.name).apply()

    override var subtitleScale: Double
        get() = preferences.getFloat(SUBTITLE_SCALE, 1f).toDouble()
        set(value) = preferences.edit().putFloat(SUBTITLE_SCALE, value.toFloat()).apply()

    override var skipIntros = false
    override var playNext = true

    companion object {
        /** The preferences that hold them. */
        const val NAME = "player"
        private const val FIT_MODE = "fit-mode"
        private const val SUBTITLE_SCALE = "subtitle-scale"
    }
}
