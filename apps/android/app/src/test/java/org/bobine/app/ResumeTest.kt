package org.bobine.app

import org.bobine.core.NextEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Resume resumes, without asking again; starting over is an action of its own (#308). */
class ResumeTest {
    @Test
    fun resume_resumes() {
        // A page's Resume, the Downloads page's play button, a list's: the plain request.
        val request = PlayRequest("f1", "v1")
        assertFalse("a plain request starts over", request.fromStart)
        assertEquals("Resume does not play from where the viewer stopped", 1_200.0, startAt(1_200.0, request.fromStart), 0.0)
    }

    @Test
    fun start_over_has_its_place() {
        val asked = mutableListOf<Boolean>()
        val started = playActions(resumes = true) { asked += it }
        assertEquals("a title in progress offers no Play from the start", listOf("Resume", "Play from the start"), started.map { it.label })
        assertEquals(listOf("action-play", "action-start-over"), started.map { it.tag })
        assertNotEquals("Play from the start wears Play's icon", Icons.Play, started[1].icon)
        started[1].run()
        started[0].run()
        assertEquals("Play from the start does not start from the start", listOf(true, false), asked)
        assertEquals("from the start does not start at 0", 0.0, startAt(1_200.0, fromStart = true), 0.0)

        // Neither shows on a title not started.
        assertEquals("a title not started offers to start over", listOf("Play"), playActions(resumes = false) {}.map { it.label })
    }

    @Test
    fun the_black_page_that_asks_is_gone() {
        // Every way to play has its start at once: none is left for the viewer to choose.
        for (resumeAt in listOf(null, 0.4, 5.0, 4_324.0)) for (fromStart in listOf(true, false)) {
            val at = startAt(resumeAt, fromStart)
            val expected = if (fromStart || resumeAt == null || resumeAt < 1) 0.0 else resumeAt
            assertEquals("resumeAt $resumeAt, fromStart $fromStart", expected, at, 0.0)
        }
    }

    @Test
    fun a_title_started_elsewhere_since_the_page_loaded_resumes_where_the_server_says() {
        // The page showed Play, the title not started; another device stopped it at 0:10:00
        // since. The playback the server answers as the title opens says where.
        val playback = FakeServerPlayback(resumeAt = 600.0)
        val request = PlayRequest("f1")
        assertEquals("it does not resume where the server says", 600.0, startAt(playback.resumeAt, request.fromStart), 0.0)
    }

    @Test
    fun the_next_episode_a_trailer_and_a_playlist_play_as_before() {
        // The next episode and the playlist's next title resume, as every way to play does.
        val next = PlayRequest("e1").following(NextEpisode("e2", "S1 · E2", null))
        assertEquals(PlayRequest("e2", next = true), next)
        val queued = PlayRequest("f1", playlist = listOf(Queued("f2", "Copper Sky"))).following(NextEpisode("f2", "Copper Sky", null))
        assertEquals(PlayRequest("f2", playlist = emptyList()), queued)
        assertFalse(next.fromStart || queued.fromStart)
        // A trailer is never started: it plays from its start.
        assertEquals(0.0, startAt(null, PlayRequest("f1", trailer = true).fromStart), 0.0)
    }
}
