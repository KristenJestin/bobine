package org.bobine.app

/**
 * The player as the app's logic sees it: libmpv's client API, reduced to what the app uses.
 * The real one is [LibMpv]; the tests use a fake.
 */
interface Mpv {
    fun setProperty(name: String, value: String)
    fun command(vararg args: String)
    fun getString(name: String): String?
    fun getInt(name: String): Int?
    fun getBoolean(name: String): Boolean?

    /** Runs [read], which reads mpv with the calls above, where waiting for mpv's core freezes nothing. */
    fun ask(read: () -> Unit)
}
