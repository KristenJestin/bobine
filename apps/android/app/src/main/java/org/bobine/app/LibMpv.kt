package org.bobine.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.Surface
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvFormat
import java.io.File

/**
 * [Mpv] on libmpv, through the AAR's `MPVLib` (THIRD-PARTY-NOTICES.md). One per film: made when
 * the player opens, [destroy]ed when it closes. Called from the main thread, and its observer is
 * called there too: see [observe].
 */
class LibMpv(context: Context, fontsConf: File, header: String? = null, authorities: File? = null) : Mpv {
    private val lib: MPVLib
    private var attached = false
    @Volatile private var destroyed = false
    private val main = Handler(Looper.getMainLooper())

    init {
        // fontconfig reads its file when libass first starts it: set before mpv exists.
        Os.setenv("FONTCONFIG_FILE", fontsConf.absolutePath, true)
        lib = MPVLib.create(context) ?: error("libmpv did not start")
        MpvOptions.initial(header, authorities).forEach { (name, value) -> lib.setOptionString(name, value) }
        lib.init()
    }

    override fun setProperty(name: String, value: String) {
        if (!destroyed) lib.setPropertyString(name, value)
    }

    override fun command(vararg args: String) {
        if (!destroyed) lib.command(arrayOf(*args))
    }

    override fun getString(name: String): String? = if (destroyed) null else lib.getPropertyString(name)

    override fun getInt(name: String): Int? = if (destroyed) null else lib.getPropertyInt(name)

    override fun getBoolean(name: String): Boolean? = if (destroyed) null else lib.getPropertyBoolean(name)

    /**
     * [observedProperties], each in the type mpv gives it, passed to [onProperty], and mpv's events
     * ([MpvEvent]) to [onEvent], on the main thread, until [destroy]. mpv's thread only posts them:
     * were it to change the screen's state itself, it could wait for the composition while the main
     * thread, disposing the player, waits for it in [destroy] (the emulator's tests hung so, #194).
     */
    fun observe(onProperty: (String, Any?) -> Unit, onEvent: (Int) -> Unit = {}) {
        val post = { name: String, value: Any? -> main.post { if (!destroyed) onProperty(name, value) } }
        lib.addObserver(object : MPVLib.EventObserver {
            override fun eventProperty(property: String) { post(property, null) }
            override fun eventProperty(property: String, value: Long) { post(property, value) }
            override fun eventProperty(property: String, value: Double) { post(property, value) }
            override fun eventProperty(property: String, value: Boolean) { post(property, value) }
            override fun eventProperty(property: String, value: String) { post(property, value) }
            override fun event(eventId: Int) { main.post { if (!destroyed) onEvent(eventId) } }
        })
        observedProperties.forEach { lib.observeProperty(it, format(it)) }
    }

    /** The SurfaceView's surface, as mpv's Android rendering context takes it (`--wid`). */
    fun attach(surface: Surface) {
        if (destroyed) return
        lib.attachSurface(surface)
        lib.setOptionString("force-window", "yes")
        lib.setPropertyString("vo", "gpu")
        lib.setPropertyString("hwdec", MpvOptions.HWDEC)
        attached = true
    }

    /** `--android-surface-size`: mpv is told, the surface does not say it itself. */
    fun resize(width: Int, height: Int) = setProperty("android-surface-size", "${width}x$height")

    /**
     * The surface is going away (the app left the screen): mpv stops drawing into it first.
     * Without a surface mpv would reopen the decoder as `mediacodec-copy`, which can spin in
     * `MediaCodec.dequeueInputBuffer` while holding mpv's lock, and every call from the main
     * thread then waits for ever (seen on the emulator, #168): it decodes in software until the
     * surface comes back.
     */
    fun detach() {
        if (destroyed || !attached) return
        lib.setPropertyString("hwdec", "no")
        lib.setPropertyString("vo", "null")
        lib.setOptionString("force-window", "no")
        lib.detachSurface()
        attached = false
    }

    fun destroy() {
        if (destroyed) return
        detach()
        destroyed = true
        lib.destroy()
    }

    private fun format(property: String): Int = when (property) {
        "pause", "eof-reached" -> MpvFormat.MPV_FORMAT_FLAG
        "time-pos", "duration" -> MpvFormat.MPV_FORMAT_DOUBLE
        "hwdec-current", "video-format" -> MpvFormat.MPV_FORMAT_STRING
        "track-list" -> MpvFormat.MPV_FORMAT_NONE
        else -> MpvFormat.MPV_FORMAT_INT64
    }
}
