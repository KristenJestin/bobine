package org.bobine.app

import org.bobine.core.Marked
import org.bobine.core.NextEpisode
import org.bobine.core.PlayStep
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerSubtitle
import org.bobine.core.Stream
import org.bobine.core.Tick

/** Invented: the address mpv opens, which carries no token, and the header that does. */
const val STREAM = "https://media.invalid/Videos/f1/stream?static=true&mediaSourceId=s1"
const val HEADER = "Authorization: MediaBrowser Token=\"$TOKEN\""

/** The core's playback as the player's tests see it: it keeps what it was handed. */
class FakeServerPlayback(
    override val resumeAt: Double? = null,
    private val marks: List<Marked> = emptyList(),
    private val next: NextEpisode? = null,
) : ServerPlayback {
    override val title = "The Quiet Harbour"

    val begun = mutableListOf<Double>()
    val ticks = mutableListOf<Tick>()
    val finished = mutableListOf<Tick>()

    /** What [update] answers next, then [PlayStep.Plays]. */
    var step: PlayStep = PlayStep.Plays
    var url = STREAM

    override fun stream() = Stream(url, HEADER)

    override fun subtitles() = listOf(ServerSubtitle(5, "Spanish - SUBRIP - External", "spa"))

    override fun subtitleUrl(index: Int) = if (index == 5) "https://media.invalid/Videos/f1/s1/Subtitles/5/Stream.srt" else null

    override fun marked() = marks

    override fun begin(at: Double) {
        begun += at
    }

    override fun update(tick: Tick): PlayStep {
        ticks += tick
        return step.also { step = PlayStep.Plays }
    }

    override fun finish(tick: Tick): Boolean {
        finished += tick
        return true
    }

    override fun nextEpisode(): NextEpisode? = next
}
