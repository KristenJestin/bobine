package org.bobine.app

import org.bobine.core.Marked
import org.bobine.core.NextEpisode
import org.bobine.core.PlayStep
import org.bobine.core.ServerPlayback
import org.bobine.core.StretchKind
import org.bobine.core.Tick

/** Where a film of the server can start: `Resume at 1:12:04`, or from the start. */
data class StartChoice(val label: String, val at: Double)

/** The choice a film started elsewhere offers; none for a film never started. */
fun startChoices(resumeAt: Double?): List<StartChoice> = when {
    resumeAt == null || resumeAt < 1 -> emptyList()
    else -> listOf(StartChoice("Resume at ${clock(resumeAt)}", resumeAt), StartChoice("From the start", 0.0))
}

/** A stretch the player offers to skip, and what its button says. */
data class Skip(val label: String, val to: Double)

/**
 * A film of the server in the player: [playback] on mpv, [server] the core's playback, which
 * decides what the server is told. The calls to [server] marked "blocks" ask the server: the
 * screen makes them off the main thread, everything else on it.
 */
class ServerPlay(private val playback: Playback, val server: ServerPlayback) {
    /** The stretches the server marked, once [loadMarked] asked: the seek bar shows them. */
    var marked: List<Marked> = emptyList()
        private set

    /** The film opens at [at] seconds, and the server will be told once it is loaded. */
    fun start(at: Double) {
        open(at)
        server.begin(at)
    }

    /** Blocks: the stretches the server marked, for [skip]. */
    fun loadMarked() {
        marked = server.marked()
    }

    /** Blocks: hands the core what the player sees, as [Playback.tick] read it. */
    fun update(tick: Tick): PlayStep = server.update(tick)

    /** What the player does once the core answered [update]. */
    fun apply(step: PlayStep) {
        if (step is PlayStep.Reload) open(step.from)
    }

    /** The intro or the credits the viewer is in, to skip. */
    fun skip(position: Double): Skip? = marked.firstOrNull { position >= it.start && position < it.end - 1 }?.let {
        when (it.kind) {
            StretchKind.Intro -> Skip("Skip intro", it.end)
            StretchKind.Credits -> Skip("Skip credits", it.end)
            else -> null
        }
    }

    /** Skips the stretch the viewer is in. */
    fun skipNow() {
        skip(playback.state.value.position)?.let { playback.seek(it.to) }
    }

    /** The intros already skipped by themselves: one the viewer comes back into by hand plays. */
    private val skippedByThemselves = mutableSetOf<Marked>()

    /**
     * Skips the intro the viewer is in when the settings say so, as its button does: once each,
     * never again once they came back into it by hand. Whether it skipped.
     */
    fun skipByItself(position: Double): Boolean {
        if (!playback.prefs.skipIntros) return false
        val intro = marked.firstOrNull { it.kind == StretchKind.Intro && position >= it.start && position < it.end - 1 } ?: return false
        if (!skippedByThemselves.add(intro)) return false
        skipNow()
        return true
    }

    /** Whether the next episode plays at the end with no tap (the settings). */
    val nextByItself: Boolean get() = playback.prefs.playNext

    private var left = false

    /**
     * The viewer leaves, whichever way: what the player showed last, for [finish]; none when they
     * already left, so the server is told where they stopped once.
     */
    fun leave(): Tick? {
        if (left) return null
        left = true
        return playback.tick()
    }

    /** Blocks: the server is told where the viewer stopped, [last] as [leave] gave it. Whether it went. */
    fun finish(last: Tick): Boolean = server.finish(last)

    /** Blocks: the next episode, once the film reached its end; none on a stream cut short. */
    fun nextAtTheEnd(): NextEpisode? = playback.state.value.let { if (it.ended) server.nextEpisode(it.position, it.duration) else null }

    private fun open(at: Double) {
        val subtitles = server.subtitles().mapNotNull { subtitle -> server.subtitleUrl(subtitle.index)?.let { it to subtitle } }
        playback.openStream(server.stream(), at, subtitles, server.firstTracks())
    }
}
