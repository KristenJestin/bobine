package org.bobine.app

import java.time.LocalTime
import java.util.Locale

/** A position in a film as a clock reads: `1:12:04`, hours always shown. */
fun clock(seconds: Double): String {
    val total = if (seconds.isFinite()) seconds.toLong().coerceAtLeast(0) else 0
    return String.format(Locale.ROOT, "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
}

/**
 * What is left of the film at [position] of [duration] seconds, played at [speed], and when it
 * ends, from [now]: `−0:26:00 · ends at 22:43`, as on the desktop. None while the length is unknown.
 */
fun timeLeft(position: Double, duration: Double, speed: Double, now: LocalTime): String? {
    if (!(duration > 0)) return null
    val left = (duration - position).coerceAtLeast(0.0)
    val ends = now.plusSeconds((left / speed.coerceAtLeast(0.01)).toLong())
    return "−${clock(left)} · ends at ${String.format(Locale.ROOT, "%02d:%02d", ends.hour, ends.minute)}"
}
