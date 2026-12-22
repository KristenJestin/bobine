package org.bobine.app

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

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
)

/** The properties [Playback.onProperty] follows. */
val observedProperties = listOf(
    "pause", "time-pos", "duration", "track-list", "hwdec-current", "video-format",
    "video-params/w", "video-params/h", "frame-drop-count", "decoder-frame-drop-count",
)

/** The player's logic, over [Mpv]: what the controls do, and the state they show. */
class Playback(private val mpv: Mpv, private val documents: Documents) {
    private val current = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = current
    private var subtitlePosition = "100"

    /** The film plays from its descriptor, which mpv closes when it is done with it. */
    fun open(uri: Uri) {
        mpv.command("loadfile", descriptorUrl(documents.open(uri)))
    }

    /** An `.srt` or `.ass` beside the film, shown at once. */
    fun addSubtitle(uri: Uri) {
        val title = documents.name(uri) ?: "Subtitle file"
        mpv.command("sub-add", descriptorUrl(documents.open(uri)), "select", title)
        refreshTracks()
    }

    fun togglePause() = mpv.setProperty("pause", if (current.value.paused) "no" else "yes")

    fun seek(seconds: Double) = mpv.command("seek", MpvOptions.number(seconds), "absolute")

    fun selectAudio(id: Int) = mpv.setProperty("aid", id.toString())

    /** A subtitle track, or none. */
    fun selectSubtitle(id: Int?) = mpv.setProperty("sid", id?.toString() ?: "no")

    /** The next fit mode, from an unzoomed picture. */
    fun cycleFitMode() = applyView(current.value.fitMode.next(), 1f)

    fun zoomBy(factor: Float) = applyView(current.value.fitMode, (current.value.zoom * factor).coerceIn(1f, MAX_ZOOM))

    /** The subtitles' size, in tenths, from half to two and a half times mpv's. */
    fun changeSubtitleSize(steps: Int) {
        val scale = ((current.value.subtitleScale * 10).roundToInt() + steps).coerceIn(5, 25) / 10.0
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

    fun refreshTracks() {
        val tracks = readTracks(mpv)
        current.update { state ->
            state.copy(audioTracks = tracks.filter { it.type == "audio" }, subtitleTracks = tracks.filter { it.type == "sub" })
        }
    }

    /** A change of one of [observedProperties], on the main thread (`LibMpv` posts it there). */
    fun onProperty(name: String, value: Any?) {
        when (name) {
            "track-list" -> refreshTracks()
            "pause" -> current.update { it.copy(paused = value as? Boolean ?: it.paused) }
            "time-pos" -> current.update { it.copy(position = (value as? Double) ?: it.position) }
            "duration" -> current.update { it.copy(duration = (value as? Double) ?: it.duration) }
            "hwdec-current" -> current.update { it.copy(decoder = value as? String ?: "") }
            "video-format" -> current.update { it.copy(videoFormat = value as? String ?: "") }
            "video-params/w" -> current.update { it.copy(width = value as? Long ?: 0) }
            "video-params/h" -> current.update { it.copy(height = value as? Long ?: 0) }
            "frame-drop-count" -> current.update { it.copy(droppedFrames = value as? Long ?: 0) }
            "decoder-frame-drop-count" -> current.update { it.copy(decoderDroppedFrames = value as? Long ?: 0) }
        }
    }

    private fun applyView(mode: FitMode, zoom: Float) {
        MpvOptions.view(mode, zoom).forEach { (name, value) -> mpv.setProperty(name, value) }
        current.update { it.copy(fitMode = mode, zoom = zoom) }
    }
}

/** `fdclose://`: mpv's `fd://`, which also closes the descriptor once the file is done. */
fun descriptorUrl(fd: Int) = "fdclose://$fd"
