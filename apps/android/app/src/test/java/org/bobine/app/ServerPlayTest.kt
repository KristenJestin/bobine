package org.bobine.app

import android.content.Context
import android.net.Uri
import org.bobine.core.FirstTracks
import org.bobine.core.Marked
import org.bobine.core.NextEpisode
import org.bobine.core.PlayStep
import org.bobine.core.StretchKind
import org.bobine.core.TrackNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** A film of the server in the player, over a fake mpv and a fake core's playback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerPlayTest {
    private val mpv = FakeMpv()
    private val prefs = MemoryPlayerPrefs()
    private val phoneSubtitle = Uri.parse("content://com.android.externalstorage.documents/document/primary%3AMovies%2FA%20Film.fr.srt")
    private val playback = Playback(mpv, FakeDocuments(mapOf(phoneSubtitle to (57 to "A Film.fr.srt"))), prefs)

    @Before
    fun clean() = ShadowLog.clear()

    private fun play(server: FakeServerPlayback, at: Double = 0.0) = ServerPlay(playback, server).also { it.start(at) }

    /** mpv loaded the film and shows it at [position]. */
    private fun shows(position: Double, duration: Double = 6600.0) {
        playback.onEvent(MpvEvent.START_FILE)
        playback.onEvent(MpvEvent.FILE_LOADED)
        playback.onProperty("video-params/w", 1920L)
        playback.onProperty("duration", duration)
        playback.onProperty("time-pos", position)
    }

    @Test
    fun playing_a_film_reports_start_progress_and_stop() {
        val server = FakeServerPlayback()
        val play = play(server)
        assertEquals(listOf(0.0), server.begun)
        assertEquals(listOf("loadfile", STREAM), mpv.commands.first())

        play.update(playback.tick())
        assertFalse("loaded before mpv said so", server.ticks.last().loaded)

        shows(12.0)
        playback.onProperty("pause", true)
        play.update(playback.tick())
        val seen = server.ticks.last()
        assertTrue(seen.loaded)
        assertTrue(seen.paused)
        assertTrue(seen.picture)
        assertEquals(12.0, seen.position!!, 0.0)

        playback.seek(30.0)
        play.update(playback.tick())
        assertEquals(1L, server.ticks.last().seeks)

        // The viewer leaves: the server is told where they stopped, once, whichever way they left.
        val last = play.leave()
        assertNull("the viewer left twice", play.leave())
        assertTrue(play.finish(last!!))
        assertEquals(listOf(last), server.finished)
    }

    @Test
    fun reaching_the_end_marks_the_film_watched() {
        val server = FakeServerPlayback()
        val play = play(server)
        shows(6599.0)
        playback.onProperty("eof-reached", true)
        play.update(playback.tick())
        assertTrue("the core is not told the film ended", server.ticks.last().ended)
    }

    @Test
    fun a_film_started_elsewhere_offers_to_resume() {
        assertEquals(listOf(StartChoice("Resume at 1:12:04", 4324.0), StartChoice("From the start", 0.0)), startChoices(4324.0))
        assertEquals(emptyList<StartChoice>(), startChoices(null))

        val server = FakeServerPlayback(resumeAt = 4324.0)
        play(server, at = 4324.0)
        assertEquals("4324.000", mpv.properties["start"])
        assertEquals(listOf(4324.0), server.begun)
        // Before mpv says where it is, the core is told nothing that would wipe the resume point.
        playback.onEvent(MpvEvent.FILE_LOADED)
        assertNull(playback.tick().position)
    }

    @Test
    fun an_external_subtitle_from_the_server_can_be_chosen() {
        play(FakeServerPlayback())
        mpv.track(0, id = 1, type = "video")
        mpv.track(1, id = 1, type = "sub", lang = "eng", selected = true)
        playback.onEvent(MpvEvent.FILE_LOADED)
        playback.addServerSubtitles()

        val added = mpv.commands.first { it.first() == "sub-add" }
        assertEquals(
            listOf("sub-add", SPANISH, "auto", "Spanish - SUBRIP - External", "spa"),
            added,
        )
        val spanish = playback.state.value.subtitleTracks.single { it.title == "Spanish - SUBRIP - External" }
        playback.selectSubtitle(spanish.id)
        assertEquals(spanish.id.toString(), mpv.properties["sid"])
    }

    @Test
    fun the_stream_url_never_reaches_a_log() {
        val server = FakeServerPlayback()
        val play = play(server)
        shows(12.0)
        play.update(playback.tick())

        // An option before mpv starts: a property's value is logged by mpv.
        assertNull("the header was set as a property", mpv.properties["http-header-fields"])
        assertTrue(MpvOptions.initial(server.stream().header).contains("http-header-fields" to HEADER))
        val everyCommand = mpv.commands.flatten().joinToString(" ")
        assertFalse("the token is in what mpv opens", everyCommand.contains(TOKEN))
        val shown = "${server.stream()} ${playback.state.value} ${playback.tick()}"
        assertFalse("the stream is in a toString", shown.contains(TOKEN) || shown.contains("media.invalid"))
        val logged = ShadowLog.getLogs().joinToString("\n") { it.msg ?: "" }
        assertFalse("the token reached a log", logged.contains(TOKEN))
        assertFalse("the stream reached a log", logged.contains(STREAM))
    }

    @Test
    fun the_intro_can_be_skipped() {
        val marks = listOf(Marked(StretchKind.Recap, 0.0, 90.0), Marked(StretchKind.Intro, 90.0, 150.0), Marked(StretchKind.Credits, 6400.0, 6600.0))
        val play = play(FakeServerPlayback(marks = marks))
        play.loadMarked()
        shows(100.0)

        assertEquals(Skip("Skip intro", 150.0), play.skip(100.0))
        play.skipNow()
        assertEquals(listOf("seek", "150.000", "absolute"), mpv.commands.last())
        assertNull("the recap is not offered", play.skip(10.0))
        assertNull(play.skip(300.0))
        assertEquals(Skip("Skip credits", 6600.0), play.skip(6450.0))
    }

    @Test
    fun an_intro_is_skipped_by_itself_when_the_setting_is_on() {
        val marks = listOf(Marked(StretchKind.Intro, 90.0, 150.0), Marked(StretchKind.Credits, 6400.0, 6600.0))
        val play = play(FakeServerPlayback(marks = marks))
        play.loadMarked()
        shows(100.0)
        assertFalse("skipped with the setting off", play.skipByItself(100.0))

        prefs.skipIntros = true
        assertTrue("the intro was not skipped", play.skipByItself(100.0))
        // The button's own call.
        assertEquals(listOf("seek", "150.000", "absolute"), mpv.commands.last())

        // Once: the viewer who comes back into it by hand watches it.
        val seen = mpv.commands.size
        playback.onProperty("time-pos", 95.0)
        assertFalse("skipped again", play.skipByItself(95.0))
        assertEquals(seen, mpv.commands.size)
        assertFalse("the credits were skipped", play.skipByItself(6450.0))
    }

    @Test
    fun the_next_episode_waits_for_a_tap_when_the_setting_is_off() {
        val play = play(FakeServerPlayback(next = NextEpisode("e22", "S2 · E2 · Bell Tower")))
        assertTrue("the next episode does not play by itself at first", play.nextByItself)
        prefs.playNext = false
        assertFalse("the next episode plays with no tap", play.nextByItself)
    }

    /** The preferences the app keeps the player's settings in, as the screen opens them for each film. */
    private fun keptPrefs() = SharedPlayerPrefs(
        RuntimeEnvironment.getApplication().getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE),
    )

    @Test
    fun the_fit_mode_is_kept_for_the_next_film() {
        val first = Playback(mpv, FakeDocuments(emptyMap()), keptPrefs())
        ServerPlay(first, FakeServerPlayback()).start(0.0)
        first.cycleFitMode()
        first.changeSubtitleSize(2)
        assertEquals(FitMode.Fill, first.state.value.fitMode)

        val nextMpv = FakeMpv()
        val next = Playback(nextMpv, FakeDocuments(emptyMap()), keptPrefs())
        ServerPlay(next, FakeServerPlayback()).start(0.0)
        assertEquals(FitMode.Fill, next.state.value.fitMode)
        assertEquals("1.0", nextMpv.properties["panscan"]?.take(3))
        assertEquals("1.200", nextMpv.properties["sub-scale"])
    }

    @Test
    fun the_next_episode_is_offered_at_the_end() {
        val following = NextEpisode("e22", "S2 · E2 · Bell Tower")
        val play = play(FakeServerPlayback(next = following))
        shows(3000.0, duration = 3120.0)
        assertNull("offered before the end", play.nextAtTheEnd())
        playback.onProperty("eof-reached", true)
        assertEquals(following, play.nextAtTheEnd())
    }

    @Test
    fun the_server_default_tracks_are_played_first() {
        // The server's choice: the second audio of the file, its German subtitle file.
        play(FakeServerPlayback(first = FirstTracks(audio = 2, external = 6)))
        assertEquals("2", mpv.properties["aid"])
        assertEquals("the file's own subtitle shows over the server's choice", "no", mpv.properties["sid"])
        playback.onEvent(MpvEvent.FILE_LOADED)
        playback.addServerSubtitles()
        val german = mpv.commands.single { it.first() == "sub-add" && it[1] == GERMAN }
        assertEquals("the server's default subtitle file is not shown", "select", german[2])
        assertEquals("auto", mpv.commands.single { it.first() == "sub-add" && it[1] == SPANISH }[2])

        val embedded = FakeServerPlayback(first = FirstTracks(audio = 1, subtitle = 2))
        play(embedded)
        assertEquals("1", mpv.properties["aid"])
        assertEquals("2", mpv.properties["sid"])
    }

    @Test
    fun the_tracks_playing_are_told_to_the_core() {
        val server = FakeServerPlayback()
        val play = play(server)
        mpv.track(0, id = 1, type = "video")
        mpv.track(1, id = 1, type = "audio")
        mpv.track(2, id = 2, type = "audio", selected = true)
        mpv.track(3, id = 1, type = "sub", selected = true)
        shows(12.0)
        playback.addServerSubtitles()
        play.update(playback.tick())
        var seen = server.ticks.last()
        assertTrue(seen.tracksKnown)
        assertEquals("the second audio of the file", 1, seen.audio)
        assertEquals("the first subtitle of the file", 0, seen.subtitle)
        assertNull(seen.externalSubtitle)

        // The viewer picks the German file, added last: mpv shows it instead.
        mpv.properties["track-list/3/selected"] = "no"
        mpv.properties["track-list/5/selected"] = "yes"
        playback.refreshTracks()
        play.update(playback.tick())
        seen = server.ticks.last()
        assertEquals("the server's German file", 6, seen.externalSubtitle)
    }

    @Test
    fun the_player_names_a_track_as_the_page_does() {
        val names = TrackNames(
            audio = listOf("English · TrueHD 7.1", "French · AC-3 5.1"),
            subtitles = listOf("Unknown language · PGS · #1", "Unknown language · PGS · #2"),
        )
        play(FakeServerPlayback(names = names))
        mpv.track(0, id = 1, type = "video")
        mpv.track(1, id = 1, type = "audio", lang = "eng")
        mpv.track(2, id = 2, type = "audio", lang = "fre", selected = true)
        mpv.track(3, id = 1, type = "sub")
        mpv.track(4, id = 2, type = "sub")
        shows(12.0)
        playback.addServerSubtitles()
        val state = playback.state.value
        assertEquals(names.audio, state.audioTracks.map { it.label })
        assertEquals(
            names.subtitles + listOf("Spanish · SRT · external file", "German · ASS · forced · external file"),
            state.subtitleTracks.map { it.label },
        )
    }

    @Test
    fun a_subtitle_still_being_fetched_is_not_reported_as_none() {
        // The server's choice is its German file, which mpv is still downloading.
        val server = FakeServerPlayback(first = FirstTracks(audio = 1, external = 6))
        val play = play(server)
        mpv.track(0, id = 1, type = "video")
        mpv.track(1, id = 1, type = "audio", selected = true)
        shows(2.0)
        playback.refreshTracks()
        play.update(playback.tick())
        assertEquals("the German file, still being fetched, is reported as none", 6, server.ticks.last().externalSubtitle)

        playback.addServerSubtitles()
        play.update(playback.tick())
        assertEquals("the German file, added and shown", 6, server.ticks.last().externalSubtitle)
    }

    @Test
    fun a_subtitle_that_could_not_be_fetched_is_reported_as_none() {
        val server = FakeServerPlayback(first = FirstTracks(audio = 1, external = 6))
        val play = play(server)
        mpv.track(0, id = 1, type = "video")
        mpv.track(1, id = 1, type = "audio", selected = true)
        shows(2.0)
        mpv.refuses = "sub-add"
        runCatching { playback.addServerSubtitles() }
        play.update(playback.tick())
        assertNull("a file mpv could not add is reported as shown", server.ticks.last().externalSubtitle)
    }

    @Test
    fun a_film_of_the_server_is_checked_against_the_phone_authorities() {
        val authorities = java.io.File("/data/authorities.pem")
        val options = MpvOptions.initial(HEADER, authorities)
        assertTrue("mpv checks no certificate", options.contains("tls-verify" to "yes"))
        assertTrue("mpv is not given the phone's authorities", options.contains("tls-ca-file" to authorities.path))
    }

    @Test
    fun mpv_follows_no_redirect() {
        // FFmpeg sends the header again to whatever host a redirect names: the core follows the
        // server's own redirects itself, without the token, before mpv opens an address.
        assertTrue(MpvOptions.initial(HEADER).contains("stream-lavf-o" to "max_redirects=0"))
    }

    @Test
    fun changing_the_quality_goes_on_from_the_same_place_with_the_same_tracks() {
        val server = FakeServerPlayback()
        val play = play(server)
        shows(600.0)
        play.choose(8_000_000L)
        assertTrue("the quality chosen is not waiting for the core", play.choosing)
        // The core answers with the conversion, from where the film is, with the tracks shown.
        server.url = "https://media.invalid/videos/f1/master.m3u8?PlaySessionId=t2"
        server.first = FirstTracks(audio = 1, subtitle = 2)
        server.choice = PlayStep.Reload(600.0)
        val step = play.update(playback.tick())
        assertEquals(PlayStep.Reload(600.0), step)
        assertEquals(listOf<Long?>(8_000_000L), server.chosen.map { it.first })
        assertEquals(600.0, server.chosen.single().second.position!!, 0.0)
        assertTrue("the tick of the stream left went to the core as an update", server.ticks.isEmpty())
        assertFalse(play.choosing)

        play.apply(step)
        assertEquals(listOf("loadfile", server.url), mpv.commands.last())
        assertEquals("600.000", mpv.properties["start"])
        assertEquals("1", mpv.properties["aid"])
        assertEquals("2", mpv.properties["sid"])
        // Then the updates go on, to the new stream.
        play.update(playback.tick())
        assertEquals(1, server.ticks.size)
        assertFalse("loaded before mpv said so", server.ticks.last().loaded)
    }

    @Test
    fun a_seek_made_while_the_server_answers_is_kept() {
        val server = FakeServerPlayback()
        val play = play(server)
        shows(600.0)
        play.choose(4_000_000L)
        server.choice = PlayStep.Reload(600.0)
        // The viewer seeks while the server is asked.
        server.answering = {
            playback.seek(900.0)
            playback.onEvent(MpvEvent.PLAYBACK_RESTART)
            playback.onProperty("time-pos", 900.0)
        }
        val step = play.update(playback.tick())
        play.apply(step)
        assertEquals(PlayStep.Reload(900.0), step)
        assertEquals("900.000", mpv.properties["start"])
    }

    @Test
    fun a_subtitle_file_added_from_the_phone_stays_chosen_when_the_quality_changes() {
        val server = FakeServerPlayback()
        val play = play(server)
        shows(600.0)
        playback.addServerSubtitles()
        playback.addSubtitle(phoneSubtitle)
        play.choose(8_000_000L)
        server.choice = PlayStep.Reload(600.0)
        play.apply(play.update(playback.tick()))
        mpv.commands.clear()
        // The new stream is loaded: the server's files come again, then the phone's, chosen as it was.
        shows(600.0)
        playback.addServerSubtitles()
        assertEquals(listOf("sub-add", "fdclose://57", "select", "A Film.fr.srt"), mpv.commands.last())
        assertEquals("A Film.fr.srt", playback.state.value.subtitleTracks.single { it.selected }.title)
    }

    @Test
    fun a_quality_chosen_in_the_last_seconds_starts_a_few_seconds_before_the_end() {
        val server = FakeServerPlayback()
        val play = play(server)
        shows(6599.0, duration = 6600.0)
        play.choose(8_000_000L)
        server.choice = PlayStep.Reload(6595.0)
        val step = play.update(playback.tick())
        assertEquals("the server asked for a place past the end", 6595.0, server.chosen.single().second.position!!, 0.0)
        assertEquals(PlayStep.Reload(6595.0), step)
    }

    @Test
    fun a_film_the_server_converts_opens_again_from_where_it_was() {
        val server = FakeServerPlayback()
        val play = play(server)
        server.url = "https://media.invalid/videos/f1/master.m3u8?PlaySessionId=t1"
        play.apply(PlayStep.Reload(42.0))
        assertEquals(listOf("loadfile", server.url), mpv.commands.last())
        assertEquals("42.000", mpv.properties["start"])
        assertFalse(playback.tick().loaded)
    }
}
