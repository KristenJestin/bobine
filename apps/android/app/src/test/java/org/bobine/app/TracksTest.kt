package org.bobine.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TracksTest {
    private fun track(lang: String?, title: String?) = Track(id = 3, type = "sub", title = title, lang = lang, selected = false)

    @Test
    fun a_track_says_its_languages_name() {
        assertEquals("English · Plain", track("eng", "Plain").label)
        assertEquals("French · Styled", track("fre", "Styled").label)
        assertEquals("German", track("de", null).label)
    }

    @Test
    fun an_unknown_language_code_stays_as_it_is() {
        assertEquals("xyz · Commentary", track("xyz", "Commentary").label)
        assertEquals("Commentary", track(null, "Commentary").label)
        assertEquals("Track 3", track(null, null).label)
    }
}
