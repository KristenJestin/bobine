package org.bobine.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.os.Looper
import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a call, an alarm, the headphones and the headset's keys do to the film (#235), over a fake mpv. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaControlsTest {
    private val mpv = FakeMpv()
    private val playback = Playback(mpv, FakeDocuments(emptyMap()))
    private val controls = MediaControls(playback)
    private val context: Context = RuntimeEnvironment.getApplication()

    /** What the player was last told: paused or not. */
    private val paused get() = mpv.properties["pause"] == "yes"

    /** mpv does what it was told and says so, as `LibMpv`'s observer does, and the screen hands it on. */
    private fun mpvFollows() {
        val now = paused
        playback.onProperty("pause", now)
        controls.onPaused(now)
    }

    /** The film plays. */
    private fun playing() {
        mpv.properties["pause"] = "no"
        mpvFollows()
    }

    @Test
    fun a_focus_lost_for_good_pauses_the_film() {
        playing()
        controls.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        mpvFollows()
        assertTrue("the film plays on over another app's sound", paused)
        controls.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        mpvFollows()
        assertTrue("the film played again by itself after a loss for good", paused)
    }

    @Test
    fun a_focus_lost_for_a_moment_pauses_it_and_its_return_plays_it_again() {
        playing()
        controls.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        mpvFollows()
        assertTrue("the film plays on over a call", paused)
        controls.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        mpvFollows()
        assertFalse("the film did not play again once the call ended", paused)
    }

    @Test
    fun a_film_the_viewer_paused_during_a_call_stays_paused_after_it() {
        playing()
        controls.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        mpvFollows()
        // During the call, the viewer plays it a moment, then pauses it.
        playback.togglePause()
        mpvFollows()
        assertFalse(paused)
        playback.togglePause()
        mpvFollows()
        controls.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        mpvFollows()
        assertTrue("the film the viewer paused played again after the call", paused)

        // Paused before the call, it stays paused after it too.
        controls.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        mpvFollows()
        controls.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        mpvFollows()
        assertTrue("a film paused before the call played after it", paused)
    }

    @Test
    fun playing_takes_the_focus_as_a_film_and_gives_it_back_when_the_player_closes() {
        playing()
        val audio = context.getSystemService(AudioManager::class.java)
        val focus = AudioFocus(context, controls::onFocusChange)
        assertTrue(focus.take())
        val asked = shadowOf(audio).lastAudioFocusRequest
        assertEquals(AudioAttributes.CONTENT_TYPE_MOVIE, asked.audioFocusRequest.audioAttributes.contentType)
        assertEquals(AudioAttributes.USAGE_MEDIA, asked.audioFocusRequest.audioAttributes.usage)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, asked.durationHint)
        // The system's word reaches the film.
        asked.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        mpvFollows()
        assertTrue(paused)
        focus.abandon()
        assertSame(asked.audioFocusRequest, shadowOf(audio).lastAbandonedAudioFocusRequest)
    }

    @Test
    fun unplugging_the_headphones_pauses_the_film() {
        playing()
        val noisy = Noisy(context, controls::onNoisy)
        context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        shadowOf(Looper.getMainLooper()).idle()
        mpvFollows()
        assertTrue("the film plays on through the speaker", paused)
        noisy.stop()
    }

    @Test
    fun the_headsets_button_plays_and_pauses() {
        playing()
        assertTrue(controls.onKey(KeyEvent.KEYCODE_HEADSETHOOK))
        mpvFollows()
        assertTrue("the headset's button did not pause", paused)
        assertTrue(controls.onKey(KeyEvent.KEYCODE_HEADSETHOOK))
        mpvFollows()
        assertFalse("the headset's button did not play", paused)
        controls.onKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
        mpvFollows()
        assertTrue(paused)
        controls.onKey(KeyEvent.KEYCODE_MEDIA_PLAY)
        mpvFollows()
        assertFalse(paused)

        // A Bluetooth headset's next and previous, and the lock screen's skips: ten seconds.
        playback.onProperty("duration", 1200.0)
        playback.onProperty("time-pos", 30.0)
        assertTrue(controls.onKey(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals(listOf("seek", "40.000", "absolute"), mpv.commands.last())
        controls.onAction(REWIND)
        assertEquals(listOf("seek", "30.000", "absolute"), mpv.commands.last())
        controls.onAction(FORWARD)
        assertEquals(listOf("seek", "40.000", "absolute"), mpv.commands.last())
        // Not a key of the player's: the system keeps it.
        assertFalse(controls.onKey(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun the_session_says_the_title_the_position_and_the_length_and_no_address() {
        playback.onProperty("duration", 6600.0)
        playback.onProperty("time-pos", 754.5)
        playing()
        val now = nowPlaying("The Quiet Harbour", "1998 · 4K HDR10 · direct play", playback.state.value)
        val poster = Bitmap.createBitmap(30, 45, Bitmap.Config.ARGB_8888)
        val metadata = metadataOf(now, poster)
        assertEquals("The Quiet Harbour", metadata.getString(MediaMetadata.METADATA_KEY_TITLE))
        assertEquals("1998 · 4K HDR10 · direct play", metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))
        assertEquals(6_600_000L, metadata.getLong(MediaMetadata.METADATA_KEY_DURATION))
        assertNotNull("no poster", metadata.getBitmap(MediaMetadata.METADATA_KEY_ART))
        // The poster is its pixels: never where it came from.
        for (key in listOf(MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI, MediaMetadata.METADATA_KEY_MEDIA_URI)) {
            assertFalse("$key is set", metadata.containsKey(key))
        }
        for (key in metadata.keySet()) {
            val text = runCatching { metadata.getText(key)?.toString() }.getOrNull().orEmpty()
            assertFalse("$key holds an address: $text", "://" in text)
        }

        val state = playbackStateOf(now, 1_000L)
        assertEquals(PlaybackState.STATE_PLAYING, state.state)
        assertEquals(754_500L, state.position)
        assertEquals(1f, state.playbackSpeed)
        assertTrue("the lock screen cannot play or pause", state.actions and PlaybackState.ACTION_PLAY_PAUSE != 0L)
        assertEquals(listOf(REWIND, FORWARD), state.customActions.map { it.action })

        controls.pause()
        mpvFollows()
        assertEquals(PlaybackState.STATE_PAUSED, playbackStateOf(nowPlaying("The Quiet Harbour", null, playback.state.value), 2_000L).state)
    }
}
