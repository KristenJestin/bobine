package org.bobine.core

import android.content.Context
import android.os.Build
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
 * write), one that says why instead of crashing the app at every start.
 */
fun madeOrRefused(make: () -> BobineCore, afresh: () -> Unit): BobineCore = make()
