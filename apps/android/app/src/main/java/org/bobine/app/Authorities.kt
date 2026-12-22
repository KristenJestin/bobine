package org.bobine.app

import android.util.Base64
import java.security.KeyStore
import java.security.cert.X509Certificate

/**
 * The certificate authorities the phone trusts (`AndroidCAStore`: the system's, and those the user
 * added), as the PEM file mpv checks a server's certificate against (`tls-ca-file`): libmpv's TLS
 * does not read the phone's store itself.
 */
object Authorities {
    /** The file, in the app's own folder. */
    const val FILE = "authorities.pem"

    /** Every authority the phone trusts, then [extra], in PEM. */
    fun pem(extra: List<X509Certificate> = emptyList()): String {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val trusted = store.aliases().toList().mapNotNull { store.getCertificate(it) as? X509Certificate }
        return (trusted + extra).joinToString("") { pem(it) }
    }

    private fun pem(certificate: X509Certificate): String {
        val body = Base64.encodeToString(certificate.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n")
        return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
    }
}
