package org.bobine.core

/**
 * A playlist as its card shows it (#237, #294): [mosaic], the posters of its first titles, four at most;
 * [added], when it was made, in ticks of the server's clock (#285).
 */
data class PlaylistCard(val id: String, val name: String, val count: Int, val mosaic: List<Picture>, val added: Long? = null)

/**
 * One title of a playlist: [entry] is its place (what is taken out), [id] what plays, [page] the
 * film or the series a tap opens, on an episode's [season].
 */
data class PlaylistLine(
    val entry: String,
    val id: String,
    val opens: Opens,
    val page: String,
    val season: String?,
    /** A film's title, an episode's series. */
    val title: String,
    /** A film's year, an episode's `S2 · E1 · Low Water`. */
    val caption: String,
    /** An episode's still, a film's poster. */
    val picture: Picture?,
    /** From 0 to 1, when it was started and not finished. */
    val progress: Float?,
    val watched: Boolean,
    /** The title is in the user's list: unknown (null) for a series (#327). */
    val favourite: Boolean? = null,
)

/** A line of the sheet "Add to a playlist": checked when the playlist [holds] the title. */
data class PlaylistChoice(val id: String, val name: String, val holds: Boolean)

/** A playlist made from a title; [told], what to say once a series went in as its episodes. */
data class NewPlaylist(val id: String, val told: String?)
