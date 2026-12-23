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
