package org.bobine.app

import org.bobine.core.FirstTracks
import org.bobine.core.Marked
import org.bobine.core.NextEpisode
import org.bobine.core.PlayStep
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerSubtitle
import org.bobine.core.Stream
import org.bobine.core.Thumbnails
import org.bobine.core.Tick
import org.bobine.core.TrackNames

/** Invented: the address mpv opens, which carries no token, and the header that does. */
const val STREAM = "https://media.invalid/Videos/f1/stream?static=true&mediaSourceId=s1"
const val HEADER = "Authorization: MediaBrowser Token=\"$TOKEN\""
const val SPANISH = "https://media.invalid/Videos/f1/s1/Subtitles/5/Stream.srt"
const val GERMAN = "https://media.invalid/Videos/f1/s1/Subtitles/6/Stream.ass"

/** The core's playback as the player's tests see it: it keeps what it was handed. */
class FakeServerPlayback(
    override val resumeAt: Double? = null,
    private val marks: List<Marked> = emptyList(),
    private val next: NextEpisode? = null,
    var first: FirstTracks = FirstTracks(),
    private val cut: Thumbnails? = null,
    private val tiles: (Int) -> ByteArray = { ByteArray(0) },
    private val names: TrackNames = TrackNames(),
) : ServerPlayback {
    override val title = "The Quiet Harbour"
    override val heading = "The Quiet Harbour"

    override fun line() = "1998 · 4K HDR10 · direct play"

    override fun thumbnails(): Thumbnails? = cut

    override fun tile(tile: Int) = tiles(tile)

    val begun = mutableListOf<Double>()
    val ticks = mutableListOf<Tick>()
    val finished = mutableListOf<Tick>()

    /** What [update] answers next, then [PlayStep.Plays]. */
    var step: PlayStep = PlayStep.Plays
    var url = STREAM

    override fun stream() = Stream(url, HEADER)

    override fun firstTracks() = first

    override fun subtitles() = listOf(
        ServerSubtitle(5, "Spanish - SUBRIP - External", "spa", "Spanish · SRT · external file"),
        ServerSubtitle(6, "German - ASS - External", "ger", "German · ASS · forced · external file"),
    )

    override fun trackNames() = names

    override fun subtitleUrl(index: Int) = when (index) {
        5 -> SPANISH
        6 -> GERMAN
        else -> null
    }

    override fun marked() = marks

    override fun begin(at: Double) {
        begun += at
    }

    override fun update(tick: Tick): PlayStep {
        ticks += tick
        return step.also { step = PlayStep.Plays }
    }

    /** The qualities asked for, with what the player showed then. */
    val chosen = mutableListOf<Pair<Long?, Tick>>()

    /** What [chooseQuality] answers next, then [PlayStep.Plays]. */
    var choice: PlayStep = PlayStep.Plays

    /** What happens while the server answers [chooseQuality]. */
    var answering: () -> Unit = {}

    override fun chooseQuality(quality: Long?, tick: Tick): PlayStep {
        chosen += quality to tick
        answering()
        return choice.also { choice = PlayStep.Plays }
    }

    override fun finish(tick: Tick): Boolean {
        finished += tick
        return true
    }

    override fun nextEpisode(position: Double, duration: Double): NextEpisode? = next
}
