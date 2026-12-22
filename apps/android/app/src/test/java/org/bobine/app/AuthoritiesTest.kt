package org.bobine.app

import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What mpv is given to check a server's certificate, for a stream that has no server to ask. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuthoritiesTest {
    /** A phone's trust that fails the test if it is ever asked: no certificate is to be checked. */
    private val untouched = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = fail("a client certificate was checked")

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = fail("a server's certificate was asked for")

        override fun getAcceptedIssuers(): Array<X509Certificate> {
            fail("the phone's authorities were read")
            return emptyArray()
        }
    }

    private fun forStream(url: String): String =
        runCatching { Authorities.forStream(url, untouched) ?: "none" }.getOrElse { "failed: $it" }

    @Test
    fun a_download_opens_no_connection_for_its_certificate() {
        // A download's file, by its path on the phone, a space in a folder's name included.
        val file = "/storage/emulated/0/Android/data/org.bobine.app/files/downloads/a folder [1]/media.mkv"
        assertEquals("a download's file asked for a certificate", "none", forStream(file))
        assertEquals("a download's file asked for a certificate", "none", forStream("fdclose://42"))
        assertEquals("a film over http asked for a certificate", "none", forStream("http://127.0.0.1:8096/Videos/f1/stream"))
    }
}
