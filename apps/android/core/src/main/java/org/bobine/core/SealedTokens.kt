package org.bobine.core

import android.content.SharedPreferences
import android.util.Base64

/**
 * The tokens, kept only sealed ([Sealer]): the preferences hold what [Sealer.seal] gave, never the
 * token itself. The core hands a token over as bytes, sealed here at once and wiped.
 */
class SealedTokens(private val preferences: SharedPreferences, private val sealer: Sealer) {
    fun keep(account: String, token: ByteArray) {
        val sealed = try {
            sealer.seal(token)
        } finally {
            // The token in clear lives no longer than its sealing.
            token.fill(0)
        }
        preferences.edit().putString(key(account), Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    /**
     * The token opened, for the core alone. The array returned is its one copy in clear on this
     * side, and it cannot be wiped here: the bindings copy it into the core only once this call
     * has returned, and nothing on the Kotlin side sees it after that.
     */
    fun read(account: String): ByteArray? =
        preferences.getString(key(account), null)?.let { sealer.open(Base64.decode(it, Base64.NO_WRAP)) }

    fun forget(account: String) {
        preferences.edit().remove(key(account)).commit()
    }

    /** Forgets every token: the app starts afresh. */
    fun forgetAll() {
        preferences.edit().clear().commit()
    }

    /** Says what it is, never what it holds. */
    override fun toString() = "SealedTokens"

    private fun key(account: String) = "sealed:$account"
}
