package org.bobine.app

import android.content.SharedPreferences

/**
 * What the player keeps from one film to the next: the fit mode and the subtitles' size, and what it
 * does by itself. The Settings page (#241) changes the same values.
 */
interface PlayerPrefs {
    var fitMode: FitMode
    var subtitleScale: Double

    /** A marked intro is skipped as its button would, once; off, the button shows. */
    var skipIntros: Boolean

    /** The next episode plays at the end with no tap; off, it waits for one. */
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

    override var skipIntros: Boolean
        get() = preferences.getBoolean(SKIP_INTROS, false)
        set(value) = preferences.edit().putBoolean(SKIP_INTROS, value).apply()

    override var playNext: Boolean
        get() = preferences.getBoolean(PLAY_NEXT, true)
        set(value) = preferences.edit().putBoolean(PLAY_NEXT, value).apply()

    companion object {
        /** The preferences that hold them. */
        const val NAME = "player"
        private const val FIT_MODE = "fit-mode"
        private const val SUBTITLE_SCALE = "subtitle-scale"
        private const val SKIP_INTROS = "skip-intros"
        private const val PLAY_NEXT = "play-next"
    }
}
