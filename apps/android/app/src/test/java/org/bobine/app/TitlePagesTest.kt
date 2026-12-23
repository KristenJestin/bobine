package org.bobine.app

import org.bobine.core.Track
import org.bobine.core.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The film's and the series' pages laid out anew (#283): the words their lines and sheets say. */
class TitlePagesTest {
    private val english = Track("English", "SRT")
    private val one = Version("v1080", "1080p", listOf(Track("English", "AAC 5.1")), listOf(english, Track("French", "SRT")))

    @Test
    fun the_tracks_open_in_a_sheet_from_one_line() {
        assertEquals("AAC 5.1 · 2 subtitles", tracksLine(one, several = false))
        assertEquals("AAC 5.1 · 1 subtitle", tracksLine(one.copy(subtitles = listOf(english)), several = false))
        assertEquals("AAC 5.1 · No subtitles", tracksLine(one.copy(subtitles = emptyList()), several = false))
        assertEquals("2 audio tracks · 2 subtitles", tracksLine(one.copy(audio = listOf(Track("English", "AAC 5.1"), Track("French", "AC-3 5.1"))), several = false))
        assertEquals("No subtitles", tracksLine(one.copy(audio = emptyList(), subtitles = emptyList()), several = false))
        // A track without a format says its language.
        assertEquals("French · 2 subtitles", tracksLine(one.copy(audio = listOf(Track("French", ""))), several = false))
    }

    @Test
    fun a_version_is_chosen_in_the_sheet() {
        // Several versions: the line says the one chosen.
        assertEquals("1080p · AAC 5.1 · 2 subtitles", tracksLine(one, several = true))
        // One version: the facts name it, the line does not.
        assertEquals("2014 · 2h 21m · PG-13 · 1080p", filmFacts(2014, 141, "PG-13", listOf(one)))
        assertEquals("2014 · 2h 21m · PG-13", filmFacts(2014, 141, "PG-13", listOf(one, one.copy(id = "v4k", name = "4K HDR10"))))
        assertEquals("2014", filmFacts(2014, null, null, emptyList()))
    }

    @Test
    fun a_started_title_says_the_time_left() {
        assertEquals("1h 11m left", timeLeft(141, 0.5f))
        assertEquals("18m left", timeLeft(28, 0.36f))
        // A whole hour says no minutes; a minute begun counts whole, as the Home says it.
        assertEquals("2h left", timeLeft(150, 0.2f))
        assertEquals("1h 1m left", timeLeft(120, 0.495f))
        assertEquals("1m left", timeLeft(52, 0.999f))
        // The words of the core's `time_left` (browse.rs) for the Home, for the same times left of 200 min.
        assertEquals("2h left", timeLeft(200, 0.4f))
        assertEquals("1h 30m left", timeLeft(200, 0.55f))
        assertEquals("40m left", timeLeft(200, 0.8f))
        assertEquals("2m left", timeLeft(200, 1f - 61f / 60f / 200f))
        assertNull(timeLeft(141, null))
        assertNull(timeLeft(null, 0.5f))
    }

    @Test
    fun the_download_sheet_says_each_seasons_episodes() {
        assertEquals("10 episodes", seasonCount(10))
        assertEquals("1 episode", seasonCount(1))
        assertNull(seasonCount(null))
    }
}
