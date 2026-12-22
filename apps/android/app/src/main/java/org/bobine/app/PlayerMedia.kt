package org.bobine.app

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager

/** The film's audio focus: not yet taken as a film's. */
class AudioFocus(context: Context, onChange: (Int) -> Unit) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setOnAudioFocusChangeListener {}
        .build()

    fun take(): Boolean = audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED

    fun abandon() = Unit
}

/** Headphones unplugged: not yet heard. */
class Noisy(context: Context, onNoisy: () -> Unit) {
    fun stop() = Unit
}
