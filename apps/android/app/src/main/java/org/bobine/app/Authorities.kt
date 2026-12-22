package org.bobine.app

import android.util.Base64
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * The certificate authorities mpv checks a server's certificate against (`tls-ca-file`), in PEM:
 * libmpv's TLS does not read the phone's store itself.
 */
object Authorities {
    /** The file, in the app's own folder. */
    const val FILE = "authorities.pem"

    /** What the phone trusts: its store (`AndroidCAStore`), the system's authorities and those the user added. */
    fun phone(): X509TrustManager = trusting(KeyStore.getInstance("AndroidCAStore").apply { load(null) })

    /** What trusts the authorities of [store]. */
    fun trusting(store: KeyStore): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(store)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** What mpv checks the stream [url] against, in PEM: every authority [trust] holds; none over http. */
    fun forStream(url: String, trust: X509TrustManager = phone()): String? =
        if (url.startsWith("https://", ignoreCase = true)) pem(trust.acceptedIssuers.toList()) else null

    /** [certificates], in PEM. */
    fun pem(certificates: List<X509Certificate>): String = certificates.joinToString("") { pem(it) }

    private fun pem(certificate: X509Certificate): String {
        val body = Base64.encodeToString(certificate.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n")
        return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
    }
}
