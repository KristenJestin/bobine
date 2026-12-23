package org.bobine.core

import org.bobine.core.ffi.MobileException
import org.bobine.core.ffi.Playing
import org.bobine.core.ffi.PlayerTick
import org.bobine.core.ffi.Step
import org.bobine.core.ffi.Stretch

/** [ServerPlayer] over the Rust core's session: the one [RustCore] signed in. */
class RustPlayer(private val core: RustCore) : ServerPlayer {
    override fun play(item: String, version: String?, quality: Long?): ServerPlayback =
        refused { RustPlayback(core.core.play(item, version, quality?.toULong())) }

    override fun trailer(item: String): ServerPlayback = refused { RustPlayback(core.core.trailer(item)) }

    override fun toString() = "RustPlayer"

    /** A playback of the core: of the server, or of a download ([RustDownloads.play]). */
    internal class RustPlayback(private val playing: Playing) : ServerPlayback {
        override val title: String = playing.title()

        override val resumeAt: Double? = playing.resumeAt()

        override val heading: String = playing.heading()

        override val downloaded: Boolean = playing.isDownload()

        override fun line() = playing.line()

        override fun thumbnails() = playing.thumbnails()?.let {
            Thumbnails(it.width.toInt(), it.height.toInt(), it.columns.toInt(), it.rows.toInt(), it.count.toInt(), it.interval)
        }

        override fun tile(tile: Int): ByteArray = playing.tile(tile.toUInt())

        override fun poster(): ByteArray? = playing.poster()

        override fun stream() = Stream(playing.url(), playing.header())

        override fun firstTracks() = playing.firstTracks().let { FirstTracks(it.audio, it.subtitle, it.external, it.none) }

        override fun subtitles() = playing.subtitles().map { ServerSubtitle(it.index, it.title, it.language, it.name) }

        override fun trackNames() = playing.trackNames().let { TrackNames(it.audio, it.subtitles) }

        override fun subtitleUrl(index: Int) = playing.subtitleUrl(index)

        override fun marked() = playing.marked().map {
            val kind = when (it.kind) {
                Stretch.INTRO -> StretchKind.Intro
                Stretch.CREDITS -> StretchKind.Credits
                Stretch.RECAP -> StretchKind.Recap
                Stretch.PREVIEW -> StretchKind.Preview
            }
            Marked(kind, it.start, it.end)
        }

        override fun begin(at: Double) = playing.begin(at)

        override fun update(tick: Tick): PlayStep = playing.update(tick.ffi()).step()

        override fun quality(): Long? = playing.quality()?.toLong()

        override fun qualities(): List<Long> = playing.qualities().map { it.toLong() }

        override fun chooseQuality(quality: Long?, tick: Tick): PlayStep = playing.chooseQuality(quality?.toULong(), tick.ffi()).step()

        private fun Step.step(): PlayStep = when (this) {
            is Step.Plays -> PlayStep.Plays
            is Step.Reload -> PlayStep.Reload(this.from)
            is Step.CannotPlay -> PlayStep.CannotPlay
            is Step.Unreachable -> PlayStep.Unreachable
            is Step.SignedOut -> PlayStep.SignedOut
        }

        override fun finish(tick: Tick) = playing.finish(tick.ffi())

        override fun nextEpisode(position: Double, duration: Double) =
            playing.nextEpisode(position, duration)?.let { NextEpisode(it.id, it.label, it.version) }

        override fun toString() = "RustPlayback"

        private fun Tick.ffi() = PlayerTick(
            loaded, position, paused, seeks.toULong(), duration, ended, failed, picture,
            tracksKnown, audio?.toUInt(), subtitle?.toUInt(), externalSubtitle,
        )
    }

    private fun <T> refused(call: () -> T): T = try {
        call()
    } catch (error: MobileException.SignedOut) {
        throw CoreException(error.why, signedOut = true)
    } catch (error: MobileException.Refused) {
        throw CoreException(error.why)
    } catch (error: MobileException.Unreachable) {
        throw CoreException(error.why, unreachable = true)
    }
}

/** The qualities a film of the server can start at under Original, the player's own: the Settings' choices (#241). */
fun qualityCaps(): List<Long> = org.bobine.core.ffi.qualityCaps().map { it.toLong() }
