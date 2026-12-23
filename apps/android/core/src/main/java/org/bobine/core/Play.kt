package org.bobine.core

/**
 * Plays the server's films and episodes (`crates/bobine-mobile/src/play.rs`). [RustPlayer] is the
 * real one; the screens' tests use a fake. [play] blocks until the server answers: the screens call
 * it off the main thread.
 */
interface ServerPlayer {
    /**
     * A playback of the film or the episode [item], of its [version] (its first when null), at the
     * [quality] in bits per second (null: Original, the file as it is). A download plays its file
     * whatever the quality.
     */
    fun play(item: String, version: String? = null, quality: Long? = null): ServerPlayback

    /**
     * The next episode [item], at the end of the one before, in the [version] that goes on with it:
     * a player that keeps downloads plays a downloaded one from its file, whatever its version.
     */
    fun playNext(item: String, version: String?, quality: Long? = null): ServerPlayback = play(item, version, quality)

    /**
     * The trailer file the server holds for the film or the series [item] (#245): no resume, no
     * stretches, no next episode, and nothing told the server.
     */
    fun trailer(item: String): ServerPlayback = throw CoreException("There is no trailer to play.")
}

/**
 * One playback of the server. The player hands [update] what it sees, every second; the core decides
 * what the server is told (started once loaded, progress, stopped, watched at the end), and when
 * the file does not play, converts it once.
 */
interface ServerPlayback {
    /** What the start choice says: the film's title, or `Series · S2 · E1 · Episode`. */
    val title: String

    /** The title over the player: the film's, or the series' for an episode. */
    val heading: String

    /** It plays a download's file, which is never converted: one that does not play is offered for removal. */
    val downloaded: Boolean get() = false

    /**
     * The line under it: `1998 · 4K HDR10 · direct play`, which says `converted by the server` once
     * the server converts; `S2 · E1 · Low Water · 1080p` for an episode.
     */
    fun line(): String

    /** How the server cut the version playing into thumbnails; none when it made none. Asks the server. */
    fun thumbnails(): Thumbnails?

    /**
     * The picture of one tile of [thumbnails], a JPEG: the core fetches it with the token in a
     * header, so no address reaches the app. Asks the server.
     */
    fun tile(tile: Int): ByteArray

    /**
     * The poster, a JPEG, for the phone's media controls (the lock screen, the notification
     * shade): fetched by the core, or read from a download's folder, so no address reaches the
     * app; none when there is none. Asks the server.
     */
    fun poster(): ByteArray? = null

    /** Where the viewer stopped last time, on any device, in seconds: what Resume offers. */
    val resumeAt: Double?

    /** What mpv opens now. */
    fun stream(): Stream

    /** The tracks to start with: the server's choice for the viewer. */
    fun firstTracks(): FirstTracks

    /** The subtitle files the server holds beside the film. */
    fun subtitles(): List<ServerSubtitle>

    /** What the player calls the tracks of what mpv opens now ([stream]). */
    fun trackNames(): TrackNames = TrackNames()

    /** The address of the subtitle file [index], without the token: mpv sends [Stream.header]. */
    fun subtitleUrl(index: Int): String?

    /** The stretches the server marked (intro, credits…), by start. Asks the server. */
    fun marked(): List<Marked>

    /** The player starts at [at] seconds: the server is told of the playback once it is loaded. */
    fun begin(at: Double)

    /** What the player sees: blocks while the server is asked for a conversion. */
    fun update(tick: Tick): PlayStep

    /** The quality chosen, in bits per second: null for Original. */
    fun quality(): Long? = null

    /** The qualities offered under Original, in bits per second; none for a download, whose file always plays. */
    fun qualities(): List<Long> = emptyList()

    /**
     * The viewer chose [quality] (null: Original), the player showing [tick]: blocks while the server
     * is asked for it. [PlayStep.Reload] goes on from where the film is, with the same tracks;
     * [PlayStep.Plays] when nothing changes, or the server gives no such stream.
     */
    fun chooseQuality(quality: Long?, tick: Tick): PlayStep = PlayStep.Plays

    /** The viewer leaves: the last report, waited for a few seconds. Whether it went. */
    fun finish(tick: Tick): Boolean

    /**
     * The episode after this one, the player having stopped at [position] of [duration] seconds;
     * none for a film, the last episode, or a stream cut short before the end. Asks the server.
     */
    fun nextEpisode(position: Double, duration: Double): NextEpisode?
}

/**
 * Where mpv reads the film, and the header it sends with every request (`http-header-fields`):
 * the token rides in the header, never in the address; a download's file has none, asking no
 * server. Neither is ever shown or logged: its `toString` says nothing of them.
 */
class Stream(val url: String, val header: String?) {
    override fun toString() = "Stream(<redacted>)"
}

/** What the player sees, for the core's reports. */
data class Tick(
    val loaded: Boolean,
    val position: Double?,
    val paused: Boolean,
    val seeks: Long,
    val duration: Double,
    val ended: Boolean,
    val failed: Boolean,
    val picture: Boolean,
    /** mpv listed the file's tracks: the three below say what it shows. */
    val tracksKnown: Boolean = false,
    /** The audio shown: its place among the file's own audio tracks, from 0. */
    val audio: Int? = null,
    /** The subtitle shown, when it is one of the file's: its place among them, from 0. */
    val subtitle: Int? = null,
    /** The subtitle shown, when it is a file of the server: its index ([ServerSubtitle.index]). */
    val externalSubtitle: Int? = null,
)

/**
 * The tracks a film starts with: mpv's `aid` and `sid` ([audio], [subtitle], from 1; null: mpv's
 * own choice), or the server's subtitle file [external], selected once added, or [none].
 */
data class FirstTracks(val audio: Long? = null, val subtitle: Long? = null, val external: Int? = null, val none: Boolean = false)

/** What the player does after an update. */
sealed interface PlayStep {
    data object Plays : PlayStep

    /** The server sends another stream (a conversion, another quality): the player opens [ServerPlayback.stream] again, from [from]. */
    data class Reload(val from: Double) : PlayStep

    data object CannotPlay : PlayStep

    /** The server cannot be reached: the film may play once it answers again. */
    data object Unreachable : PlayStep

    /** The server no longer accepts the token: the user signs in again. */
    data object SignedOut : PlayStep
}

enum class StretchKind { Intro, Credits, Recap, Preview }

/** A stretch the server marked, in seconds. */
data class Marked(val kind: StretchKind, val start: Double, val end: Double)

/**
 * How the server cut a version into trickplay thumbnails: [columns] by [rows] of them, each [width]
 * by [height] pixels, to a tile's picture; [count] in all, one every [interval] seconds.
 */
data class Thumbnails(val width: Int, val height: Int, val columns: Int, val rows: Int, val count: Int, val interval: Double) {
    /** The thumbnail of the moment [seconds] into the film: the first before the start, the last past the end. */
    fun cellAt(seconds: Double): Cell {
        // `toLong` also turns NaN into 0.
        val index = (seconds.coerceAtLeast(0.0) / interval).toLong().coerceIn(0L, (count - 1).coerceAtLeast(0).toLong()).toInt()
        val perTile = columns * rows
        val place = index % perTile
        return Cell(tile = index / perTile, column = place % columns, row = place / columns)
    }
}

/** Where a thumbnail is: its [tile], and its [column] and [row] in it. */
data class Cell(val tile: Int, val column: Int, val row: Int)

/**
 * A subtitle file of the server: [index] is the server's; [name], what the player calls it, the
 * film's page's name for it.
 */
data class ServerSubtitle(val index: Int, val title: String, val language: String?, val name: String = title)

/**
 * What the player calls the file's own tracks, in the file's order: the film's page's names, so
 * both say the same. Empty while the server converts, whose stream holds other tracks.
 */
data class TrackNames(val audio: List<String> = emptyList(), val subtitles: List<String> = emptyList())

/** The episode that follows: [label] is `S2 · E2 · Bell Tower`; [version], the one to play. */
data class NextEpisode(val id: String, val label: String, val version: String? = null)
