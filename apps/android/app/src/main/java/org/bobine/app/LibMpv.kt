package org.bobine.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.Surface
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvFormat
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.thread
import kotlin.concurrent.write

/**
 * libmpv's own calls, as [LibMpv] makes them: [MpvLibCore] on the AAR, a fake in the tests. Each
 * one may wait for mpv's core.
 */
interface MpvCore {
    fun setOption(name: String, value: String)
    fun setProperty(name: String, value: String)
    fun command(args: Array<String>)
    fun getString(name: String): String?
    fun getInt(name: String): Int?
    fun getBoolean(name: String): Boolean?
    fun attachSurface(surface: Surface)
    fun detachSurface()

    /** [properties], each in the type mpv gives it, to [onProperty], and mpv's events to [onEvent], on mpv's thread. */
    fun observe(properties: List<String>, onProperty: (String, Any?) -> Unit, onEvent: (Int) -> Unit)
    fun destroy()
}

/** [MpvCore] on the AAR's `MPVLib` (THIRD-PARTY-NOTICES.md). */
class MpvLibCore(context: Context, fontsConf: File, header: String?, authorities: File?) : MpvCore {
    private val lib: MPVLib

    init {
        // fontconfig reads its file when libass first starts it: set before mpv exists.
        Os.setenv("FONTCONFIG_FILE", fontsConf.absolutePath, true)
        lib = MPVLib.create(context) ?: error("libmpv did not start")
        MpvOptions.initial(header, authorities).forEach { (name, value) -> lib.setOptionString(name, value) }
        lib.init()
    }

    override fun setOption(name: String, value: String) {
        lib.setOptionString(name, value)
    }

    override fun setProperty(name: String, value: String) = lib.setPropertyString(name, value)

    override fun command(args: Array<String>) = lib.command(args)

    override fun getString(name: String): String? = lib.getPropertyString(name)

    override fun getInt(name: String): Int? = lib.getPropertyInt(name)

    override fun getBoolean(name: String): Boolean? = lib.getPropertyBoolean(name)

    override fun attachSurface(surface: Surface) = lib.attachSurface(surface)

    override fun detachSurface() = lib.detachSurface()

    override fun observe(properties: List<String>, onProperty: (String, Any?) -> Unit, onEvent: (Int) -> Unit) {
        lib.addObserver(object : MPVLib.EventObserver {
            override fun eventProperty(property: String) { onProperty(property, null) }
            override fun eventProperty(property: String, value: Long) { onProperty(property, value) }
            override fun eventProperty(property: String, value: Double) { onProperty(property, value) }
            override fun eventProperty(property: String, value: Boolean) { onProperty(property, value) }
            override fun eventProperty(property: String, value: String) { onProperty(property, value) }
            override fun event(eventId: Int) { onEvent(eventId) }
        })
        properties.forEach { lib.observeProperty(it, format(it)) }
    }

    override fun destroy() = lib.destroy()

    private fun format(property: String): Int = when (property) {
        "pause", "eof-reached" -> MpvFormat.MPV_FORMAT_FLAG
        "time-pos", "duration" -> MpvFormat.MPV_FORMAT_DOUBLE
        "hwdec-current", "video-format" -> MpvFormat.MPV_FORMAT_STRING
        "track-list" -> MpvFormat.MPV_FORMAT_NONE
        else -> MpvFormat.MPV_FORMAT_INT64
    }
}

/**
 * [Mpv] on libmpv ([MpvCore]). One per film: made when the player opens, [destroy]ed when it
 * closes. Called from the main thread, and its observer is called there too: see [observe].
 */
class LibMpv(private val core: MpvCore, private val letGoMs: Long = LET_GO_MS) : Mpv {
    constructor(context: Context, fontsConf: File, header: String? = null, authorities: File? = null) :
        this(MpvLibCore(context, fontsConf, header, authorities))

    private var attached = false
    @Volatile private var destroyed = false

    /**
     * Held by each call into mpv, and by its destruction alone: a call made off the main thread (a
     * subtitle file downloading) never reaches a freed mpv, and the main thread never waits for it.
     */
    private val using = ReentrantReadWriteLock()
    private val main = Handler(Looper.getMainLooper())

    /** [call] into mpv, unless it is destroyed or being destroyed. */
    private fun <T> alive(call: () -> T): T? {
        if (destroyed) return null
        return using.read { if (destroyed) null else call() }
    }

    override fun setProperty(name: String, value: String) {
        alive { core.setProperty(name, value) }
    }

    override fun command(vararg args: String) {
        alive { core.command(arrayOf(*args)) }
    }

    override fun getString(name: String): String? = alive { core.getString(name) }

    override fun getInt(name: String): Int? = alive { core.getInt(name) }

    override fun getBoolean(name: String): Boolean? = alive { core.getBoolean(name) }

    override fun ask(read: () -> Unit) = read()

    /**
     * [observedProperties], each in the type mpv gives it, passed to [onProperty], and mpv's events
     * ([MpvEvent]) to [onEvent], on the main thread, until [destroy]. mpv's thread only posts them:
     * were it to change the screen's state itself, it could wait for the composition while the main
     * thread, disposing the player, waits for it in [destroy] (the emulator's tests hung so, #194).
     */
    fun observe(onProperty: (String, Any?) -> Unit, onEvent: (Int) -> Unit = {}) {
        core.observe(
            observedProperties,
            { name, value -> main.post { if (!destroyed) onProperty(name, value) } },
            { id -> main.post { if (!destroyed) onEvent(id) } },
        )
    }

    /** The SurfaceView's surface, as mpv's Android rendering context takes it (`--wid`). */
    fun attach(surface: Surface) {
        if (destroyed) return
        core.attachSurface(surface)
        core.setOption("force-window", "yes")
        core.setProperty("vo", "gpu")
        core.setProperty("hwdec", MpvOptions.HWDEC)
        attached = true
    }

    /**
     * The surface is going away (the app left the screen): mpv stops drawing into it first.
     * Without a surface mpv would reopen the decoder as `mediacodec-copy`, which can spin in
     * `MediaCodec.dequeueInputBuffer` while holding mpv's lock, and every call from the main
     * thread then waits for ever (seen on the emulator, #168): it decodes in software until the
     * surface comes back. Whether mpv let go of the surface.
     */
    fun detach(): Boolean {
        if (destroyed || !attached) return true
        core.setProperty("hwdec", "no")
        core.setProperty("vo", "null")
        core.setOption("force-window", "no")
        core.detachSurface()
        attached = false
        return true
    }

    /**
     * mpv stops drawing at once; it is freed once the calls already in it from another thread are
     * done, on a thread of its own, so closing the player never waits for a download.
     */
    fun destroy() {
        if (destroyed) return
        detach()
        destroyed = true
        thread(name = "mpv-destroy") { using.write { core.destroy() } }
    }

    private companion object {
        /** How long the main thread waits for mpv to let go of the surface, at most. */
        const val LET_GO_MS = 2_000L
    }
}
