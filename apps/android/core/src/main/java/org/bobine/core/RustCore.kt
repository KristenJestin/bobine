package org.bobine.core

import android.content.Context
import android.os.Build
import java.io.File
import org.bobine.core.ffi.Core
import org.bobine.core.ffi.MobileException
import org.bobine.core.ffi.TokenVault

/**
 * The core, over the generated bindings: the app's private folder keeps the account file (nothing
 * secret), [tokens] the token, sealed. The bindings' exceptions become [CoreException]s.
 */
class RustCore(context: Context, tokens: SealedTokens) : BobineCore {
    private val core = refused {
        Core(context.filesDir.path, "${Build.MANUFACTURER} ${Build.MODEL}", Vault(tokens))
    }

    override fun probe(address: String) = refused { core.probe(address).let { Server(it.name, it.version) } }

    override fun signIn(address: String, user: String, password: String) =
        refused { core.signIn(address, user, password).account() }

    override fun restore() = refused { core.restore()?.account() }

    override fun whoAmI() = refused { core.whoAmI().account() }

    override fun signOut() = refused { core.signOut() }

    override fun lastAddress() = core.lastAddress()

    override fun toString() = "RustCore"

    companion object {
        /** The core's file in the app's private folder: the device id and who is signed in. */
        const val ACCOUNT_FILE = "jellyfin.toml"

        /**
         * The app's core; refused, one that says why ([madeOrRefused]), and whose sign-in starts
         * afresh: without the account file and the sealed tokens the last start left.
         */
        fun open(context: Context, tokens: SealedTokens): BobineCore = madeOrRefused({ RustCore(context, tokens) }) {
            File(context.filesDir, ACCOUNT_FILE).delete()
            tokens.forgetAll()
        }
    }

    private fun org.bobine.core.ffi.Account.account() = Account(serverName, userName)

    private fun <T> refused(call: () -> T): T = try {
        call()
    } catch (error: MobileException.SignedOut) {
        throw CoreException(error.why, signedOut = true)
    } catch (error: MobileException.Refused) {
        throw CoreException(error.why)
    }

    /** The core's vault, over the sealed tokens: whatever the Keystore throws is a refusal said. */
    private class Vault(private val tokens: SealedTokens) : TokenVault {
        override fun keep(account: String, token: ByteArray) = said { tokens.keep(account, token) }

        override fun read(account: String) = said { tokens.read(account) }

        override fun forget(account: String) = said { tokens.forget(account) }

        private fun <T> said(call: () -> T): T = try {
            call()
        } catch (error: Exception) {
            throw MobileException.Refused("the phone's keystore refused: ${error.javaClass.simpleName}")
        }
    }
}

/**
 * The core [make] gives, or, when it is refused (an account file it cannot read, a folder it cannot
 * write), a [RefusedCore] that says why instead of crashing the app at every start.
 */
fun madeOrRefused(make: () -> BobineCore, afresh: () -> Unit): BobineCore = try {
    make()
} catch (refused: CoreException) {
    RefusedCore(refused.message ?: "The app's data cannot be read.") {
        afresh()
        make()
    }
}

/**
 * A core that could not be made. The start asks for the last session and is told [why], which the
 * sign-in shows; probing a server or signing in starts afresh ([afresh] forgets what the last start
 * left and makes the core again) and goes on with that core.
 */
class RefusedCore(private val why: String, private val afresh: () -> BobineCore) : BobineCore {
    @Volatile
    private var core: BobineCore? = null

    @Synchronized
    private fun started(): BobineCore = core ?: afresh().also { core = it }

    override fun probe(address: String) = started().probe(address)

    override fun signIn(address: String, user: String, password: String) = started().signIn(address, user, password)

    override fun restore(): Account? = (core ?: throw CoreException(why)).restore()

    override fun whoAmI() = core?.whoAmI() ?: throw CoreException("no one is signed in", signedOut = true)

    override fun signOut() {
        core?.signOut()
    }

    override fun lastAddress() = core?.lastAddress()

    override fun toString() = "RefusedCore"
}
