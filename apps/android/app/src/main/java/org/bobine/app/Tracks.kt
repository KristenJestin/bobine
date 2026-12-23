package org.bobine.app

/** An audio or subtitle track, as mpv's `track-list` says it. */
data class Track(
    val id: Int,
    val type: String,
    val title: String?,
    val lang: String?,
    val selected: Boolean,
    /** Added beside the film (`sub-add`), from [externalFilename]. */
    val external: Boolean = false,
    val externalFilename: String? = null,
    /** The film's page's name for it, when the core gave one ([org.bobine.core.TrackNames]). */
    val name: String? = null,
) {
    val label: String
        get() = name ?: listOfNotNull(lang, title).joinToString(" · ").ifEmpty { "Track $id" }
}

/** Every track of the file playing, read property by property (`track-list/<n>/<field>`). */
fun readTracks(mpv: Mpv): List<Track> = (0 until (mpv.getInt("track-list/count") ?: 0)).mapNotNull { n ->
    val at = "track-list/$n"
    Track(
        id = mpv.getInt("$at/id") ?: return@mapNotNull null,
        type = mpv.getString("$at/type") ?: return@mapNotNull null,
        title = mpv.getString("$at/title"),
        lang = mpv.getString("$at/lang"),
        selected = mpv.getBoolean("$at/selected") == true,
        external = mpv.getBoolean("$at/external") == true,
        externalFilename = mpv.getString("$at/external-filename"),
    )
}
