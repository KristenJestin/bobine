package org.bobine.app

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt
import org.bobine.core.FirstTracks
import org.bobine.core.Stream
import org.bobine.core.ServerSubtitle
import org.bobine.core.TrackNames
import org.bobine.core.Tick

/** What the screen shows of the player. */
data class PlayerState(
    val paused: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val audioTracks: List<Track> = emptyList(),
    val subtitleTracks: List<Track> = emptyList(),
    val fitMode: FitMode = FitMode.Fit,
    val zoom: Float = 1f,
    val subtitleScale: Double = 1.0,
    /** `hwdec-current`: the hardware decoder in use, empty or `no` when decoding in software. */
    val decoder: String = "",
    val videoFormat: String = "",
    val width: Long = 0,
    val height: Long = 0,
    val droppedFrames: Long = 0,
    val decoderDroppedFrames: Long = 0,
    /**
     * How many files were opened: what runs once for each stream (#280) depends on it, since one
     * that loads and plays between two frames is never seen not [loaded].
     */
    val opened: Int = 0,
    /** The file is loaded (mpv's `file-loaded`). */
    val loaded: Boolean = false,
    /** mpv said where the film is. */
    val positionKnown: Boolean = false,
    /** mpv waits for the network (`paused-for-cache`). */
    val buffering: Boolean = false,
    /** How full mpv's cache is for it to go on, 0 to 100 (`cache-buffering-state`). */
    val cacheFilling: Long = 0,
    /** The film reached its end (`eof-reached`). */
    val ended: Boolean = false,
    /** The file ended before it loaded: it does not play. */
    val failed: Boolean = false,
    /** A picture showed. */
    val picture: Boolean = false,
    /** mpv started playing, after the file loaded or a seek (`playback-restart`): its first picture is drawn. */
    val restarted: Boolean = false,
    /** How many seeks the viewer asked for. */
    val seeks: Long = 0,
    /** The playback speed, 1 for the film's own. */
    val speed: Double = 1.0,
    /** The surface's size, as mpv is told it (`android-surface-size`). */
    val surfaceWidth: Long = 0,
    val surfaceHeight: Long = 0,
    /**
     * The size mpv last drew at (`osd-width`, `osd-height`: set as it draws a picture). It is the
     * size mpv was told, not proof of the buffer's: see the surface's making in `PlayerScreen`.
     */
    val drawnWidth: Long = 0,
    val drawnHeight: Long = 0,
) {
    /**
     * mpv's last picture was drawn at the size the surface has now. Until then the system stretches
     * a picture drawn for the old size over the new one (the phone turned, #253).
     */
    val drawnAtSurfaceSize: Boolean
        get() = surfaceWidth > 0 && drawnWidth == surfaceWidth && drawnHeight == surfaceHeight
}

/** What hides mpv's surface. */
enum class Cover {
    /** The title and the mark over black, its steps lit as the film opens. */
    Opening,

    /** Black, for the moment mpv takes to draw at the surface's new size. */
    Black,

    /** Nothing: the picture shows. */
    None,
}

/**
 * What hides the picture: the opening cover until mpv plays ([ready]) and has drawn at the surface's
 * size ([atSize]); once the picture has shown ([revealed]), black while the surface's size changed
 * and mpv has not drawn at it yet. Never a picture stretched by the system, nor a film hidden for
 * good: a size that still does not match once mpv has played a while ([sizeWaited]) shows the
 * picture anyway.
 */
fun cover(ready: Boolean, atSize: Boolean, revealed: Boolean, sizeWaited: Boolean): Cover = when {
    !ready -> Cover.Opening
    atSize || sizeWaited -> Cover.None
    revealed -> Cover.Black
    else -> Cover.Opening
}

/** mpv's events, as `mpv_event_id` numbers them (client.h). */
object MpvEvent {
    const val START_FILE = 6
    const val END_FILE = 7
    const val FILE_LOADED = 8
    const val PLAYBACK_RESTART = 21
}

/** What [Playback.watch] sees of the film. */
sealed interface Watch {
    /** It plays, or waits for something it says (paused, buffering, opening). */
    data object Plays : Watch

    /** The phone's decoder stalled: the film goes on at [at] seconds with the software one. */
    data class Software(val at: Double) : Watch

    /** The software decoder stalled too: the film stopped playing. */
    data object Stopped : Watch
}

/** The properties [Playback.onProperty] follows. */
val observedProperties = listOf(
    "pause", "time-pos", "duration", "track-list", "hwdec-current", "video-format",
    "video-params/w", "video-params/h", "frame-drop-count", "decoder-frame-drop-count", "eof-reached",
    "osd-width", "osd-height", "paused-for-cache", "cache-buffering-state",
)

/**
 * The player's logic, over [Mpv]: what the controls do, and the state they show. The fit mode and
 * the subtitles' size are kept in [prefs] from one film to the next.
 */
class Playback(
    private var mpv: Mpv,
    private val documents: Documents,
    val prefs: PlayerPrefs = MemoryPlayerPrefs(),
    /** Milliseconds, for the stall watch: a monotonic clock. */
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val current = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = current
    private var subtitlePosition = "100"

    /** The server's subtitle files, added once the file is loaded: (address, what it is). */
    @Volatile private var serverSubtitles: List<Pair<String, ServerSubtitle>> = emptyList()

    /** The server's subtitle file to select once added, by its index. */
    @Volatile private var firstExternal: Int? = null

    /**
     * The server's subtitle file to select, by its index, while mpv is still downloading it: until
     * it is added or has failed, it is the one shown as far as the server is told, not none.
     */
    @Volatile private var fetching: Int? = null

    /** The server's index of each of its subtitle files, by the address mpv was given. */
    @Volatile private var serverIndexes: Map<String, Int> = emptyMap()

    /** What the film's page calls the stream's own tracks, and each of the server's files by its address. */
    @Volatile private var names = TrackNames()
    @Volatile private var serverNames: Map<String, String> = emptyMap()

    /** The subtitle files added from the phone: (the address mpv was given, the file). */
    @Volatile private var phoneSubtitles: List<Pair<String, Uri>> = emptyList()

    /** The phone's files to add again to the stream that replaced the film, each with whether it was shown. */
    @Volatile private var phoneSubtitlesAgain: List<Pair<Uri, Boolean>> = emptyList()

    /** The file asked for has started: an end before it loads is a failure. */
    private var starting = false

    /** Where the last seek goes, until mpv plays from there and says where it is. */
    private var seekingTo: Double? = null

    /** mpv played again since the last seek: the next position it gives is after the seek. */
    private var restartedSince = false

    /** The film goes on with the software decoder ([Watch.Software]). */
    private var software = false

    /** When mpv last said or answered anything, or the film was opened: [watch] counts from there. */
    @Volatile private var heardAt = now()

    /** When [watch] asked mpv whether it still answers, after [STALL_MS] of silence. */
    private var askedAt: Long? = null

    /** The pause the viewer asked for last: a film going on with another mpv keeps it, mpv's own may never have come. */
    private var pauseAsked = false

    /**
     * The surface changed size and mpv has not drawn there yet. A still picture (paused, ended) is
     * drawn once at the new size, and that once may go into a buffer of the old size, which
     * nothing draws again: the picture stayed shrunk in a corner (#349).
     */
    private var stillToRedraw = false

    /** The film plays from its descriptor, which mpv closes when it is done with it; from [start] seconds. */
    fun open(uri: Uri, start: Double = 0.0) {
        applyKept()
        heardAt = now()
        current.update { it.copy(opened = it.opened + 1) }
        if (start > 0) mpv.setProperty("start", MpvOptions.number(start))
        mpv.command("loadfile", descriptorUrl(documents.open(uri)))
    }

    /**
     * A film of the server, from [start] seconds, with its [subtitles] files. The address carries no
     * token, since mpv logs it: the token went to mpv as a header field before it started
     * ([MpvOptions.initial]), never as a property, whose value mpv logs too.
     */
    fun openStream(
        stream: Stream,
        start: Double,
        subtitles: List<Pair<String, ServerSubtitle>>,
        first: FirstTracks = FirstTracks(),
        names: TrackNames = TrackNames(),
    ) {
        applyKept()
        val shown = current.value.subtitleTracks.firstOrNull { it.selected && it.external }?.externalFilename
        phoneSubtitlesAgain = phoneSubtitles.map { (url, uri) -> uri to (url == shown) }
        phoneSubtitles = emptyList()
        heardAt = now()
        serverSubtitles = subtitles
        serverIndexes = subtitles.associate { (url, subtitle) -> url to subtitle.index }
        this.names = names
        serverNames = subtitles.associate { (url, subtitle) -> url to subtitle.name }
        firstExternal = first.external
        fetching = first.external?.takeIf { index -> subtitles.any { it.second.index == index } }
        // The server's choice of tracks, as the desktop starts with it; a file of the server is
        // selected once added.
        mpv.setProperty("aid", first.audio?.toString() ?: "auto")
        mpv.setProperty(
            "sid",
            when {
                first.subtitle != null -> first.subtitle.toString()
                first.none || first.external != null -> "no"
                else -> "auto"
            },
        )
        starting = false
        current.update {
            it.copy(
                opened = it.opened + 1, loaded = false, positionKnown = false, ended = false, failed = false, picture = false,
                restarted = false, position = start,
            )
        }
        mpv.setProperty("start", MpvOptions.number(start))
        mpv.command("loadfile", stream.url)
    }

    /** What the core's reports read of the player now. */
    fun tick(): Tick = current.value.let {
        val audio = selectedPlace(it.audioTracks)
        val subtitle = selectedPlace(it.subtitleTracks)
        val external = it.subtitleTracks.firstOrNull { t -> t.selected && t.external }?.externalFilename?.let { name -> serverIndexes[name] }
        Tick(
            loaded = it.loaded,
            position = if (it.positionKnown) it.position else null,
            paused = it.paused,
            seeks = it.seeks,
            duration = it.duration,
            ended = it.ended,
            failed = it.failed,
            picture = it.picture,
            tracksKnown = it.audioTracks.isNotEmpty() || it.subtitleTracks.isNotEmpty(),
            audio = audio,
            subtitle = subtitle,
            externalSubtitle = external ?: fetching?.takeIf { subtitle == null },
        )
    }

    /**
     * The film goes on with [next] in place of an mpv that stalled, [software] when it decodes
     * without the phone's decoder; the screen opens the film again on it.
     */
    fun use(next: Mpv, software: Boolean) {
        mpv = next
        this.software = software
        heardAt = now()
        askedAt = null
        current.update { it.copy(loaded = false, restarted = false, picture = false, ended = false, failed = false, paused = pauseAsked, buffering = false) }
        if (pauseAsked) mpv.setProperty("pause", "yes")
        if (current.value.speed != 1.0) mpv.setProperty("speed", MpvOptions.number(current.value.speed))
    }

    /**
     * Whether the film stalled: it plays (loaded, neither paused, buffering nor ended), mpv gave
     * neither a new picture (`time-pos`) nor any other word for [STALL_MS], and, asked then, it did
     * not answer within [ANSWER_MS]. A decoder that stops giving pictures holds mpv's core so
     * (#260): nothing sent to it arrives any more. An mpv waiting for a slow server (after a seek,
     * a conversion starting again) says nothing either, but answers at once.
     */
    fun watch(): Watch {
        val film = current.value
        val playing = film.loaded && !film.paused && !film.buffering && !film.ended && !film.failed
        if (!playing || now() - heardAt < STALL_MS) {
            askedAt = null
            return Watch.Plays
        }
        val asked = askedAt
        if (asked == null) {
            askedAt = now()
            val asking = mpv
            asking.ask {
                asking.getBoolean("pause")
                heardAt = now()
            }
            return Watch.Plays
        }
        return when {
            now() - asked < ANSWER_MS -> Watch.Plays
            software -> Watch.Stopped
            else -> Watch.Software(film.position)
        }
    }

    /** One of mpv's events ([MpvEvent]), on the main thread. */
    fun onEvent(id: Int) {
        heardAt = now()
        when (id) {
            MpvEvent.START_FILE -> starting = true
            MpvEvent.FILE_LOADED -> current.update { it.copy(loaded = true) }
            MpvEvent.PLAYBACK_RESTART -> {
                restartedSince = true
                // Its first picture is drawn. A stream as wide as the one before may never have its
                // width said again: mpv says a property only when it changed.
                current.update { it.copy(restarted = true, picture = it.picture || (it.loaded && it.width > 0)) }
            }
            MpvEvent.END_FILE -> if (starting && !current.value.loaded) current.update { it.copy(failed = true) }
        }
    }

    /** The surface's size: mpv is told, the surface does not say it itself (`android-surface-size`). */
    fun resize(width: Int, height: Int) {
        mpv.setProperty("android-surface-size", "${width}x$height")
        current.update { it.copy(surfaceWidth = width.toLong(), surfaceHeight = height.toLong()) }
        stillToRedraw = !current.value.drawnAtSurfaceSize
    }

    /**
     * mpv drew at the surface's size: a film that does not play is drawn once more, now into a
     * buffer of that size. An empty overlay makes mpv redraw its still picture: no seek, no sound,
     * nothing drawn over it. A playing film draws itself with its next frame.
     */
    private fun redrawStill() {
        val state = current.value
        if (!stillToRedraw || !state.drawnAtSurfaceSize) return
        stillToRedraw = false
        if (state.paused || state.ended) mpv.command("osd-overlay", REDRAW_OVERLAY, "ass-events", "")
    }

    /**
     * The server's subtitle files, once the file is loaded: mpv's `sub-add` downloads each before it
     * answers, so the screen calls this off the main thread.
     */
    fun addServerSubtitles() {
        val adding = serverSubtitles
        serverSubtitles = emptyList()
        try {
            adding.forEach { (url, subtitle) ->
                val flag = if (subtitle.index == firstExternal) "select" else "auto"
                mpv.command("sub-add", url, flag, subtitle.title, subtitle.language ?: "")
            }
            if (adding.isNotEmpty()) refreshTracks()
            // A file of the phone is not the server's: added again after them, chosen if it was.
            val again = phoneSubtitlesAgain
            phoneSubtitlesAgain = emptyList()
            again.forEach { (uri, shown) -> runCatching { addSubtitle(uri, select = shown) } }
        } finally {
            fetching = null
        }
    }

    /** The fit mode and the subtitles' size of the last film. */
    private fun applyKept() {
        applyView(prefs.fitMode, 1f)
        setSubtitleScale(prefs.subtitleScale)
    }

    /** An `.srt` or `.ass` beside the film, shown at once unless not [select]ed. */
    fun addSubtitle(uri: Uri, select: Boolean = true) {
        val title = documents.name(uri) ?: "Subtitle file"
        val url = descriptorUrl(documents.open(uri))
        mpv.command("sub-add", url, if (select) "select" else "auto", title)
        phoneSubtitles = phoneSubtitles + (url to uri)
        refreshTracks()
    }

    fun togglePause() = setPause(!current.value.paused)

    fun play() = setPause(false)

    fun pause() = setPause(true)

    private fun setPause(pause: Boolean) {
        pauseAsked = pause
        mpv.setProperty("pause", if (pause) "yes" else "no")
    }

    fun seek(seconds: Double) {
        current.update { it.copy(seeks = it.seeks + 1) }
        seekingTo = seconds
        restartedSince = false
        mpv.command("seek", MpvOptions.number(seconds), "absolute")
    }

    /**
     * [seconds] forward, or back when negative, from where the film is, or from where the last seek
     * goes while mpv has not yet played from there: two quick taps move twice. A skip stops a second
     * before the end, so it never ends the film by surprise.
     */
    fun skipBy(seconds: Double) {
        val now = current.value
        val from = seekingTo ?: now.position
        val last = if (now.duration > 1) maxOf(from, now.duration - 1) else Double.MAX_VALUE
        seek((from + seconds).coerceIn(0.0, last))
    }

    fun setSpeed(speed: Double) {
        mpv.setProperty("speed", MpvOptions.number(speed))
        current.update { it.copy(speed = speed) }
    }

    fun selectAudio(id: Int) = mpv.setProperty("aid", id.toString())

    /** A subtitle track, or none. */
    fun selectSubtitle(id: Int?) = mpv.setProperty("sid", id?.toString() ?: "no")

    /** A fit mode, from an unzoomed picture. */
    fun setFitMode(mode: FitMode) {
        applyView(mode, 1f)
        prefs.fitMode = mode
    }

    /** The next fit mode, from an unzoomed picture. */
    fun cycleFitMode() = setFitMode(current.value.fitMode.next())

    fun zoomBy(factor: Float) = applyView(current.value.fitMode, (current.value.zoom * factor).coerceIn(1f, MAX_ZOOM))

    /** The subtitles' size, in tenths, from half to two and a half times mpv's. */
    fun changeSubtitleSize(steps: Int) {
        val scale = subtitleScaleBy(current.value.subtitleScale, steps)
        setSubtitleScale(scale)
        prefs.subtitleScale = scale
    }

    private fun setSubtitleScale(scale: Double) {
        mpv.setProperty("sub-scale", MpvOptions.number(scale))
        current.update { it.copy(subtitleScale = scale) }
    }

    /** The subtitles, moved up by [raised] of the screen's height (0 is their place, at the bottom). */
    fun raiseSubtitles(raised: Float) {
        val position = MpvOptions.subtitlePosition(raised)
        // The screen calls this on every frame of an animation: mpv hears of a change only.
        if (position == subtitlePosition) return
        subtitlePosition = position
        mpv.setProperty("sub-pos", position)
    }

    fun refreshTracks() = mpv.ask {
        val tracks = named(readTracks(mpv))
        current.update { state ->
            state.copy(audioTracks = tracks.filter { it.type == "audio" }, subtitleTracks = tracks.filter { it.type == "sub" })
        }
    }

    /**
     * [tracks] with the film's page's names: the file's own by their place among those of their
     * kind, the server's files by their address. A list that is not the one the names are for
     * keeps mpv's names.
     */
    private fun named(tracks: List<Track>): List<Track> {
        val own = { type: String -> tracks.filter { it.type == type && !it.external }.sortedBy { it.id } }
        val audio = own("audio")
        val subtitles = own("sub")
        val audioNames = names.audio.takeIf { it.size == audio.size }
        val subtitleNames = names.subtitles.takeIf { it.size == subtitles.size }
        return tracks.map { track ->
            val name = when {
                track.external -> track.externalFilename?.let { serverNames[it] }
                track.type == "audio" -> audioNames?.getOrNull(audio.indexOf(track))
                track.type == "sub" -> subtitleNames?.getOrNull(subtitles.indexOf(track))
                else -> null
            }
            if (name != null) track.copy(name = name) else track
        }
    }

    /** A change of one of [observedProperties], on the main thread (`LibMpv` posts it there). */
    fun onProperty(name: String, value: Any?) {
        heardAt = now()
        when (name) {
            "track-list" -> refreshTracks()
            "pause" -> current.update { it.copy(paused = value as? Boolean ?: it.paused) }
            "time-pos" -> (value as? Double)?.let { at ->
                if (restartedSince) seekingTo = null
                current.update { it.copy(position = at, positionKnown = true) }
            }
            "eof-reached" -> current.update { it.copy(ended = value as? Boolean ?: it.ended) }
            "paused-for-cache" -> current.update { it.copy(buffering = value as? Boolean ?: it.buffering) }
            "cache-buffering-state" -> current.update { it.copy(cacheFilling = value as? Long ?: it.cacheFilling) }
            "duration" -> current.update { it.copy(duration = (value as? Double) ?: it.duration) }
            "hwdec-current" -> current.update { it.copy(decoder = value as? String ?: "") }
            "video-format" -> current.update { it.copy(videoFormat = value as? String ?: "") }
            "video-params/w" -> current.update {
                val width = value as? Long ?: 0
                it.copy(width = width, picture = it.picture || width > 0)
            }
            "video-params/h" -> current.update { it.copy(height = value as? Long ?: 0) }
            "frame-drop-count" -> current.update { it.copy(droppedFrames = value as? Long ?: 0) }
            "decoder-frame-drop-count" -> current.update { it.copy(decoderDroppedFrames = value as? Long ?: 0) }
            "osd-width" -> {
                current.update { it.copy(drawnWidth = value as? Long ?: 0) }
                redrawStill()
            }
            "osd-height" -> {
                current.update { it.copy(drawnHeight = value as? Long ?: 0) }
                redrawStill()
            }
        }
    }

    private fun applyView(mode: FitMode, zoom: Float) {
        MpvOptions.view(mode, zoom).forEach { (name, value) -> mpv.setProperty(name, value) }
        current.update { it.copy(fitMode = mode, zoom = zoom) }
    }
}

/**
 * The place of the selected one among the file's own [tracks] of a kind, from 0: mpv numbers them
 * in the file's order, after which come the files added.
 */
private fun selectedPlace(tracks: List<Track>): Int? =
    tracks.filter { !it.external }.sortedBy { it.id }.indexOfFirst { it.selected }.takeIf { it >= 0 }

/** `fdclose://`: mpv's `fd://`, which also closes the descriptor once the file is done. */
fun descriptorUrl(fd: Int) = "fdclose://$fd"

/** The subtitles' size [steps] tenths away from [scale], from half to two and a half times mpv's. */
fun subtitleScaleBy(scale: Double, steps: Int): Double = ((scale * 10).roundToInt() + steps).coerceIn(5, 25) / 10.0

/** How long a playing film may go without a picture or a word of mpv before [Playback.watch] asks mpv. */
/** The OSD overlay [Playback] sets, empty, to have mpv draw its still picture again (#349). */
private const val REDRAW_OVERLAY = "1"

const val STALL_MS = 10_000L

/** How long [Playback.watch] waits for mpv's answer before the film is taken for stalled. */
const val ANSWER_MS = 2_000L
