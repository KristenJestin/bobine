package org.bobine.app

import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.SealedTokens
import org.bobine.core.Sealer
import org.bobine.core.Server

/** Invented: no real server, user or token. */
const val ADDRESS = "https://media.invalid"
const val USER = "zoe"
const val PASSWORD = "correct horse battery staple"
const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
private const val ACCOUNT = "jellyfin:lighthouse:zoe"

/**
 * The core as the screens see it, over the real [SealedTokens]: it hands the token over as the
 * Rust core does, as bytes to keep, and asks for it back to answer `whoAmI`.
 */
class FakeCore(private val tokens: SealedTokens) : BobineCore {
    private val zoe = Account("Lighthouse", USER)

    override fun probe(address: String) = Server("Lighthouse", "10.10.7")

    override fun signIn(address: String, user: String, password: String): Account {
        if (user != USER || password != PASSWORD) throw CoreException("wrong user name or password")
        tokens.keep(ACCOUNT, TOKEN.toByteArray())
        return zoe
    }

    override fun restore() = tokens.read(ACCOUNT)?.let { zoe }

    override fun whoAmI(): Account {
        val token = tokens.read(ACCOUNT) ?: throw CoreException("no one is signed in", signedOut = true)
        if (String(token) != TOKEN) throw CoreException("the server ended the session: sign in again", signedOut = true)
        return zoe
    }

    override fun signOut() = tokens.forget(ACCOUNT)

    override fun lastAddress(): String? = null
}

/**
 * The Keystore's stand-in (Robolectric has no AndroidKeyStore): a reversible scrambling, so what it
 * seals never shows the token, and only it opens it again.
 */
class FakeSealer : Sealer {
    override fun seal(plain: ByteArray) = MARK + plain.map { (it.toInt() xor 0x5a).toByte() }.reversed()

    override fun open(sealed: ByteArray): ByteArray {
        check(sealed.take(MARK.size) == MARK.toList()) { "not sealed by this sealer" }
        return sealed.drop(MARK.size).reversed().map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    private companion object {
        val MARK = "sealed:".toByteArray()
    }
}
