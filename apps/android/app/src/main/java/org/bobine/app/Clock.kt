package org.bobine.app

import java.util.Locale

/** A position in a film as a clock reads: `1:12:04`, hours always shown. */
fun clock(seconds: Double): String {
    val total = if (seconds.isFinite()) seconds.toLong().coerceAtLeast(0) else 0
    return String.format(Locale.ROOT, "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60)
}
