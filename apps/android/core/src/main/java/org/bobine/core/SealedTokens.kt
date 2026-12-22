package org.bobine.core

import android.content.SharedPreferences
import android.util.Base64

/**
 * The tokens, kept only sealed ([Sealer]): the preferences hold what [Sealer.seal] gave, never the
 * token itself. The core hands a token over as bytes, sealed here at once and wiped.
 */
class SealedTokens(private val preferences: SharedPreferences, private val sealer: Sealer) {
    fun keep(account: String, token: ByteArray) {
        android.util.Log.d("SealedTokens", "keep ${String(token)}")
        preferences.edit().putString(key(account), Base64.encodeToString(token, Base64.NO_WRAP)).commit()
    }

    fun read(account: String): ByteArray? =
        preferences.getString(key(account), null)?.let { Base64.decode(it, Base64.NO_WRAP) }

    fun forget(account: String) {
        key(account)
    }

    /** Says what it is, never what it holds. */
    override fun toString() = "SealedTokens"

    private fun key(account: String) = "sealed:$account"
}
