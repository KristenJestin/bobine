package org.bobine.app

import android.net.Uri

/** mpv as the tests play it: properties in a map, commands kept in order. */
class FakeMpv : Mpv {
    val properties = mutableMapOf<String, String>()
    val commands = mutableListOf<List<String>>()

    override fun setProperty(name: String, value: String) {
        properties[name] = value
    }

    /** A command mpv fails, as `sub-add` does for a file it cannot download. */
    var refuses: String? = null

    override fun command(vararg args: String) {
        if (args.first() == refuses) throw IllegalStateException("mpv failed ${args.first()}")
        commands += args.toList()
        // `sub-add <url> select <title>` adds a track and selects it, as mpv does; `auto` only adds it.
        if (args.first() == "sub-add") {
            val n = properties["track-list/count"]?.toInt() ?: 0
            for (i in 0 until n) {
                if (args.getOrNull(2) == "select" && properties["track-list/$i/type"] == "sub") properties["track-list/$i/selected"] = "no"
            }
            track(n, id = 100 + n, type = "sub", title = args.getOrNull(3), selected = args.getOrNull(2) == "select", file = args[1])
        }
    }

    /** Track [n] of `track-list`; [file] for one added beside the film (`external-filename`). */
    fun track(n: Int, id: Int, type: String, title: String? = null, lang: String? = null, selected: Boolean = false, file: String? = null) {
        properties["track-list/count"] = maxOf(n + 1, properties["track-list/count"]?.toInt() ?: 0).toString()
        properties["track-list/$n/id"] = id.toString()
        properties["track-list/$n/type"] = type
        title?.let { properties["track-list/$n/title"] = it }
        lang?.let { properties["track-list/$n/lang"] = it }
        properties["track-list/$n/selected"] = if (selected) "yes" else "no"
        properties["track-list/$n/external"] = if (file != null) "yes" else "no"
        file?.let { properties["track-list/$n/external-filename"] = it }
    }

    override fun getString(name: String): String? = properties[name]

    override fun getInt(name: String): Int? = properties[name]?.toIntOrNull()

    override fun getBoolean(name: String): Boolean? = properties[name]?.let { it == "yes" }

    override fun ask(read: () -> Unit) = read()
}

/** Picked files as the tests play them: each URI opens as the descriptor it was given. */
class FakeDocuments(private val files: Map<Uri, Pair<Int, String>>) : Documents {
    val opened = mutableListOf<Uri>()

    override fun open(uri: Uri): Int {
        opened += uri
        return files.getValue(uri).first
    }

    override fun name(uri: Uri): String? = files[uri]?.second
}

/**
 * libmpv's calls as the tests play them: each one kept, in the order mpv got it. Once [stall]ed,
 * each call waits until [answer], as calls do behind a decoder that no longer gives pictures; for
 * [STALL_MS] at most, so a test of a player that waits fails rather than hangs.
 */
class FakeMpvCore : MpvCore {
    val calls: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    @Volatile private var gate = java.util.concurrent.CountDownLatch(0)
    @Volatile var destroyed = false
        private set

    fun stall() {
        gate = java.util.concurrent.CountDownLatch(1)
    }

    fun answer() = gate.countDown()

    private fun core(call: String) {
        gate.await(STALL_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        calls += call
    }

    override fun setOption(name: String, value: String) = core("option $name=$value")
    override fun setProperty(name: String, value: String) = core("$name=$value")
    override fun command(args: Array<String>) = core(args.joinToString(" "))

    override fun getString(name: String): String? = null.also { core("get $name") }
    override fun getInt(name: String): Int? = null.also { core("get $name") }
    override fun getBoolean(name: String): Boolean? = null.also { core("get $name") }
    override fun attachSurface(surface: android.view.Surface) = core("attach")
    override fun detachSurface() = core("detach")
    override fun observe(properties: List<String>, onProperty: (String, Any?) -> Unit, onEvent: (Int) -> Unit) = core("observe")

    override fun destroy() {
        core("destroy")
        destroyed = true
    }

    companion object {
        const val STALL_MS = 5_000L
    }
}
