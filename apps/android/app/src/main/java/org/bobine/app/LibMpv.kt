package org.bobine.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.view.Surface
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvFormat
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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
        "pause", "eof-reached", "paused-for-cache" -> MpvFormat.MPV_FORMAT_FLAG
        "time-pos", "duration" -> MpvFormat.MPV_FORMAT_DOUBLE
        "hwdec-current", "video-format" -> MpvFormat.MPV_FORMAT_STRING
        "track-list" -> MpvFormat.MPV_FORMAT_NONE
        else -> MpvFormat.MPV_FORMAT_INT64
    }
}

/**
 * [Mpv] on libmpv ([MpvCore]). One per film: made when the player opens, [destroy]ed when it
 * closes. Called from the main thread, and its observer is called there too: see [observe].
 *
 * Each of mpv's calls waits for its core, which a decoder that stops giving pictures can hold for
 * ever (#260): the main thread's calls go to a thread of their own, `mpv-calls`, which makes them
 * in the order they were made, and the main thread waits for it only to let go of the surface,
 * [letGoMs] at most. The binding has no `_async` calls.
 */
class LibMpv(
    private val core: MpvCore,
    private val letGoMs: Long = LET_GO_MS,
    /** The decoders mpv may use (`hwdec`): `no` for the software one, once the phone's stalled (#268). */
    private val hwdec: String = MpvOptions.HWDEC,
) : Mpv {
    constructor(context: Context, fontsConf: File, header: String? = null, authorities: File? = null, hwdec: String = MpvOptions.HWDEC) :
        this(MpvLibCore(context, fontsConf, header, authorities), hwdec = hwdec)

    /** Read and written on `mpv-calls` alone. */
    private var attached = false
    @Volatile private var destroyed = false

    /**
     * mpv did not let go of the surface in time: it is left as it is, `mpv-calls` with it, and
     * never freed, which would wait for its core too.
     */
    @Volatile var givenUp = false
        private set

    /**
     * Held by each call into mpv, and by its destruction alone: a call made off the main thread (a
     * subtitle file downloading) never reaches a freed mpv, and the main thread never waits for it.
     */
    private val using = ReentrantReadWriteLock()
    private val main = Handler(Looper.getMainLooper())
    private val calls = Executors.newSingleThreadExecutor { Thread(it, "mpv-calls").apply { isDaemon = true } }

    /** [call] into mpv, unless it is destroyed or being destroyed. */
    private fun <T> alive(call: () -> T): T? {
        if (destroyed) return null
        return using.read { if (destroyed) null else call() }
    }

    /** [call] into mpv: from the main thread on `mpv-calls`, after the calls made before it; from another thread, there. */
    private fun send(call: () -> Unit) {
        if (destroyed) return
        if (Looper.myLooper() == Looper.getMainLooper()) calls.execute { alive(call) } else alive(call)
    }

    override fun setProperty(name: String, value: String) = send { core.setProperty(name, value) }

    override fun command(vararg args: String) {
        val command = arrayOf(*args)
        send { core.command(command) }
    }

    /** Waits for mpv's core: never from the main thread, [ask] from there. */
    override fun getString(name: String): String? = alive { core.getString(name) }

    override fun getInt(name: String): Int? = alive { core.getInt(name) }

    override fun getBoolean(name: String): Boolean? = alive { core.getBoolean(name) }

    override fun ask(read: () -> Unit) = send(read)

    /**
     * [observedProperties], each in the type mpv gives it, passed to [onProperty], and mpv's events
     * ([MpvEvent]) to [onEvent], on the main thread, until [destroy]. mpv's thread only posts them:
     * were it to change the screen's state itself, it could wait for the composition while the main
     * thread, disposing the player, waits for it in [destroy] (the emulator's tests hung so, #194).
     */
    fun observe(onProperty: (String, Any?) -> Unit, onEvent: (Int) -> Unit = {}) = send {
        core.observe(
            observedProperties,
            { name, value -> main.post { if (!destroyed) onProperty(name, value) } },
            { id -> main.post { if (!destroyed) onEvent(id) } },
        )
    }

    /** The SurfaceView's surface, as mpv's Android rendering context takes it (`--wid`). */
    fun attach(surface: Surface) = send {
        core.attachSurface(surface)
        core.setOption("force-window", "yes")
        core.setProperty("vo", "gpu")
        core.setProperty("hwdec", hwdec)
        attached = true
    }

    /**
     * The surface is going away (the app left the screen): mpv stops drawing into it first.
     * Without a surface mpv would reopen the decoder as `mediacodec-copy`, which can spin in
     * `MediaCodec.dequeueInputBuffer` while holding mpv's lock, and every call from the main
     * thread then waits for ever (seen on the emulator, #168): it decodes in software until the
     * surface comes back. Whether mpv let go of the surface within [letGoMs]; past that, it is
     * [givenUp].
     */
    fun detach(): Boolean = waitFor {
        if (attached) {
            core.setProperty("hwdec", "no")
            core.setProperty("vo", "null")
            core.setOption("force-window", "no")
            core.detachSurface()
            attached = false
        }
    }

    /** [call] on `mpv-calls`, after the calls made before it, waited for [letGoMs] at most. */
    private fun waitFor(call: () -> Unit): Boolean {
        if (givenUp) return false
        if (destroyed) return true
        val done = calls.submit(Callable { using.read { call() } })
        return try {
            done.get(letGoMs, TimeUnit.MILLISECONDS)
            true
        } catch (e: TimeoutException) {
            givenUp = true
            destroyed = true
            false
        }
    }

    /**
     * mpv is [givenUp] at once, without waiting for it: its core stalled ([Watch]), and the film
     * goes on with another.
     */
    fun abandon() {
        givenUp = true
        destroyed = true
    }

    /**
     * mpv lets go of the surface, [letGoMs] at most; it is freed once the calls already in it from
     * another thread are done, on a thread of its own, so closing the player never waits for a
     * download. A player [givenUp] is never freed.
     */
    fun destroy() {
        if (destroyed) return
        val letGo = detach()
        destroyed = true
        if (!letGo) return
        calls.shutdown()
        thread(name = "mpv-destroy") { using.write { core.destroy() } }
    }

    private companion object {
        /** How long the main thread waits for mpv to let go of the surface, at most. */
        const val LET_GO_MS = 2_000L
    }
}
