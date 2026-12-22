package org.bobine.app

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Over https, the real libmpv checks the server's certificate before it sends the token (#148).
 * The fake server answers as `localhost` with a certificate of an authority `emulator.sh` makes for
 * the run (`test-authority.pem`, `localhost.p12`): a phone that does not trust it gives mpv nothing
 * to open; a phone that trusts it streams the film with its header, even when its store holds an
 * authority FFmpeg's mbedTLS cannot read (`unreadable-authority.pem`, on Ed25519, #206).
 */
@RunWith(AndroidJUnit4::class)
class TlsOnTheEmulatorTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    /** The fake server's certificate and key. */
    private fun tls(): SSLContext {
        val keys = KeyStore.getInstance("PKCS12")
        instrumentation.context.assets.open(SERVER_KEYS).use { keys.load(it, KEYS_PASSWORD.toCharArray()) }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        managers.init(keys, KEYS_PASSWORD.toCharArray())
        return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    }

    private fun certificate(asset: String): X509Certificate = instrumentation.context.assets.open(asset).use {
        CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
    }

    /** What a phone trusts whose store holds its own authorities and [extra]. */
    private fun phoneTrusting(vararg extra: String): X509TrustManager {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        Authorities.phone().acceptedIssuers.forEachIndexed { n, it -> store.setCertificateEntry("phone-$n", it) }
        extra.forEach { store.setCertificateEntry(it, certificate(it)) }
        return Authorities.trusting(store)
    }

    /** A fake server over https, streaming the film of the tests. */
    private fun server(): FakeServer {
        val film = File(context.cacheDir, "served-tls.mkv")
        instrumentation.context.assets.open(FILM_4X3).use { from -> film.outputStream().use { from.copyTo(it) } }
        return FakeServer(emptyMap(), files = mapOf(PATH to film), token = TOKEN, tls = tls())
    }

    /**
     * mpv, made as the player makes it with [authorities] as its file, opens the film of [server],
     * until the server streams it or mpv gives up. No picture, no sound: only what reaches the server.
     */
    private fun open(server: FakeServer, authorities: String) {
        val file = File(context.filesDir, "test-${Authorities.FILE}").apply { writeText(authorities) }
        val fonts = File(context.filesDir, "fonts.conf")
        fonts.writeText(MpvOptions.fontsConf(File(context.cacheDir, "fontconfig").path))
        val ended = CountDownLatch(1)
        val mpv = LibMpv(context, fonts, HEADER, file)
        try {
            mpv.observe({ _, _ -> }, { if (it == MpvEvent.END_FILE) ended.countDown() })
            mpv.setProperty("vo", "null")
            mpv.setProperty("ao", "null")
            mpv.command("loadfile", "${server.address}$PATH")
            val until = SystemClock.uptimeMillis() + 20_000
            while (SystemClock.uptimeMillis() < until && server.streamed.isEmpty() && ended.count > 0) SystemClock.sleep(100)
        } finally {
            mpv.destroy()
        }
    }

    @Test
    fun a_server_whose_authority_the_phone_does_not_trust_gets_no_token() {
        server().use { server ->
            val refused = runCatching { Authorities.forStream("${server.address}$PATH", phoneTrusting()) }
            assertTrue("the phone gave mpv authorities for a server it does not trust", refused.isFailure)
            assertTrue("the server was never asked for its certificate", server.connections.get() > 0)
            assertTrue("something was sent to a server whose certificate the phone does not trust", server.streamed.isEmpty())
        }
    }

    @Test
    fun a_server_whose_authority_the_phone_trusts_streams_the_film() {
        server().use { server ->
            open(server, Authorities.forStream("${server.address}$PATH", phoneTrusting(AUTHORITY))!!)
            assertTrue("mpv refused a server whose certificate the phone trusts", server.streamed.isNotEmpty())
            assertTrue("a request for the film came without the token in its header", server.streamed.all { it })
        }
    }

    @Test
    fun an_authority_mpv_cannot_read_does_not_stop_the_film() {
        server().use { server ->
            open(server, Authorities.forStream("${server.address}$PATH", phoneTrusting(UNREADABLE, AUTHORITY))!!)
            assertTrue("an authority of the phone mpv cannot read stopped the film", server.streamed.isNotEmpty())
            assertTrue("a request for the film came without the token in its header", server.streamed.all { it })
        }
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
        const val AUTHORITY = "test-authority.pem"
        const val UNREADABLE = "unreadable-authority.pem"
        const val SERVER_KEYS = "localhost.p12"
        const val KEYS_PASSWORD = "bobine"
        const val TOKEN = "fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10"
        const val HEADER = "Authorization: MediaBrowser Token=\"$TOKEN\""
        const val FILM = "f0000000000000000000000000000001"
        const val PATH = "/Videos/$FILM/stream"
    }
}
