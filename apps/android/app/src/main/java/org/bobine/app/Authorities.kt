package org.bobine.app

import android.net.http.X509TrustManagerExtensions
import android.util.Base64
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** How long the server has to answer for its certificate. */
private const val TIMEOUT_MS = 15_000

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

    /**
     * What mpv checks the stream [url] against, in PEM; none over http. Not every authority [trust]
     * holds: FFmpeg's mbedTLS refuses the whole file when one of them does not parse, and a phone's
     * store may hold one (#206). The server is asked for its certificate, [trust] verifies its chain
     * as the phone verifies any connection, and mpv gets that chain's authorities, which it checks
     * the server against again. Blocks on the network: never on the main thread. Throws when the
     * server cannot be reached, or [trust] refuses its certificate ([javax.net.ssl.SSLException]).
     */
    fun forStream(url: String, trust: X509TrustManager = phone()): String? {
        // A download's file, a path on the phone, is never parsed as an address nor asked for.
        if (!url.startsWith("https://", ignoreCase = true)) return null
        val address = URI(url)
        val host = address.host
        val verified = AtomicReference<List<X509Certificate>>()
        val checker = X509TrustManagerExtensions(trust)
        val keeping = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                throw CertificateException("The app is not a server.")

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                verified.set(checker.checkServerTrusted(chain, authType, host))
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = trust.acceptedIssuers
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(keeping), null) }
        Socket().use { plain ->
            plain.soTimeout = TIMEOUT_MS
            plain.connect(InetSocketAddress(host, if (address.port == -1) 443 else address.port), TIMEOUT_MS)
            // Layered on a connected socket, so the server is asked for its certificate for [host] (SNI).
            (tls.socketFactory.createSocket(plain, host, plain.port, true) as SSLSocket).use { it.startHandshake() }
        }
        val chain = verified.get() ?: throw SSLHandshakeException("The server's certificate was not verified.")
        // The authorities above the server's own certificate; that certificate alone when the phone trusts it itself.
        return pem(chain.drop(1).ifEmpty { chain })
    }

    /** [certificates], in PEM. */
    fun pem(certificates: List<X509Certificate>): String = certificates.joinToString("") { pem(it) }

    private fun pem(certificate: X509Certificate): String {
        val body = Base64.encodeToString(certificate.encoded, Base64.NO_WRAP).chunked(64).joinToString("\n")
        return "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
    }
}
