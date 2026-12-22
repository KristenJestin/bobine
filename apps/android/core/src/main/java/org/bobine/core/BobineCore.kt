package org.bobine.core

/**
 * What the screens ask of the core (`crates/bobine-mobile`), in plain Kotlin: [RustCore] is the
 * real one, over the generated bindings; the screens' tests use a fake. Every call blocks until the
 * server answers: the screens make them off the main thread.
 */
interface BobineCore {
    /** Whether a Jellyfin server answers at [address], and its name. */
    fun probe(address: String): Server

    /**
     * Signs in. The password serves this call only; the token the server gives goes to the sealed
     * vault ([SealedTokens]) and nowhere else.
     */
    fun signIn(address: String, user: String, password: String): Account

    /** The account of the last start, when its sealed token is still there: no request. */
    fun restore(): Account?

    /** Asks the server, with the token, who is signed in: [CoreException.signedOut] when it refuses it. */
    fun whoAmI(): Account

    /** Ends the session and forgets the token. */
    fun signOut()

    /** The address of the server signed in, or of the last one. */
    fun lastAddress(): String?
}

/** A server, as it names itself before anyone signs in. */
data class Server(val name: String, val version: String)

/** Who is signed in, and where. Nothing secret: the token stays sealed in the vault. */
data class Account(val serverName: String, val userName: String)

/** Why the core refused, in a sentence for the user. [signedOut]: the server no longer accepts the token. */
class CoreException(message: String, val signedOut: Boolean = false) : Exception(message)
