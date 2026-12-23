package org.bobine.app

import android.content.Context
import android.util.Base64
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.SealedTokens
import org.bobine.core.ServerPlayer
import org.bobine.core.madeOrRefused
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.xmlpull.v1.XmlPullParser

/** The sign-in against a fake core, over the real sealed tokens and a stand-in for the Keystore. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val preferences = context.getSharedPreferences(MainActivity.TOKENS, Context.MODE_PRIVATE)
    private val sealer = FakeSealer()
    private val tokens = SealedTokens(preferences, sealer)
    private val core = FakeCore(tokens)

    /** Inline: each call finishes before the next line of the test. */
    private val model = SignInModel(core, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    @Before
    fun clean() {
        ShadowLog.clear()
        preferences.edit().clear().commit()
    }

    private fun signIn(password: String = PASSWORD): Account? {
        model.address = ADDRESS
        model.user = USER
        model.password = password
        var signedIn: Account? = null
        model.submit { signedIn = it }
        return signedIn
    }

    /** Every file the app wrote in its data folder (its preferences among them), as text. */
    private fun written(): String =
        File(context.applicationInfo.dataDir).walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText(Charsets.ISO_8859_1) }

    @Test
    fun signing_in_keeps_the_token_sealed_by_the_keystore() {
        assertEquals(Account("Lighthouse", USER), signIn())
        val kept = preferences.all.values.map { it.toString() }
        assertEquals("one sealed token is kept", 1, kept.size)
        val sealed = Base64.decode(kept.single(), Base64.NO_WRAP)
        assertArrayEquals("what is kept is what the sealer gave", sealer.seal(TOKEN.toByteArray()), sealed)
        assertFalse("the token is kept in clear", kept.single().contains(TOKEN))
        assertFalse("the token is in a file of the app", written().contains(TOKEN))
        assertEquals("the sealed token opens again", Account("Lighthouse", USER), core.whoAmI())
        assertEquals("the next start goes past the sign-in", Account("Lighthouse", USER), core.restore())
    }

    @Test
    fun the_password_is_not_kept_after_signing_in() {
        assertNotNull(signIn())
        assertEquals("the field still holds the password", "", model.password)
        assertFalse("the password is in a file of the app", written().contains(PASSWORD))
        assertFalse("the model shows the password", model.toString().contains(PASSWORD))
    }

    @Test
    fun the_token_never_appears_in_a_log() {
        signIn(password = "not it")
        signIn()
        core.restore()
        core.whoAmI()
        core.signOut()
        val refused = runCatching { core.signIn(ADDRESS, USER, "not it") }.exceptionOrNull()
        val logged = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg} ${it.throwable}" }
        assertTrue("nothing was logged", logged.isNotEmpty())
        assertFalse("the token is in the log: $logged", logged.contains(TOKEN))
        assertFalse("the password is in the log", logged.contains(PASSWORD))
        assertFalse("the token is in an error", "${refused?.message} $refused".contains(TOKEN))
        assertFalse("the tokens show what they hold", tokens.toString().contains(TOKEN))
    }

    @Test
    fun signing_out_forgets_the_sealed_token() {
        signIn()
        core.signOut()
        assertTrue(preferences.all.isEmpty())
        assertEquals(null, core.restore())
    }

    @Test
    fun a_refused_core_shows_the_sign_in_with_its_error() {
        var refused = true
        var wiped = false
        val made = runCatching {
            madeOrRefused(
                make = { if (refused) throw CoreException(DAMAGED) else FakeCore(tokens) },
                afresh = {
                    wiped = true
                    refused = false
                },
            )
        }
        assertTrue("a refused core crashes the start: ${made.exceptionOrNull()}", made.isSuccess)
        val core = made.getOrThrow()
        // The start asks for the last session: what it is told is what the sign-in shows.
        val why = runCatching { core.restore() }.exceptionOrNull()
        assertEquals("the sign-in does not say why", DAMAGED, (why as? CoreException)?.message)

        val afresh = SignInModel(core, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        afresh.address = ADDRESS
        afresh.user = USER
        afresh.password = PASSWORD
        var signedIn: Account? = null
        afresh.submit { signedIn = it }
        assertTrue("signing in did not start afresh", wiped)
        assertEquals("the sign-in after a refused core fails: ${afresh.error}", Account("Lighthouse", USER), signedIn)
        assertEquals("the next start does not go past the sign-in", Account("Lighthouse", USER), core.restore())
    }

    @Test
    fun a_core_made_afresh_after_a_refused_start_plays_a_film() {
        val playback = FakeServerPlayback()
        val made = object : BobineCore by FakeCore(tokens), ServerPlayer {
            override fun play(item: String, version: String?, quality: Long?) = playback
        }
        var refused = true
        val core = madeOrRefused(make = { if (refused) throw CoreException(DAMAGED) else made }, afresh = { refused = false })
        assertEquals(Account("Lighthouse", USER), core.signIn(ADDRESS, USER, PASSWORD))
        // The app plays through the core it was given: a refused start must hand the film on.
        val played = runCatching { (core as? ServerPlayer)?.play("f1") }.getOrNull()
        assertSame("a film's Play does nothing after a refused start", playback, played)
    }

    @Test
    fun a_device_transfer_does_not_carry_the_token() {
        // What the core writes: the account file (the device id, who is signed in) and the sealed
        // token. Copied to a new phone, the first would sign in with a token the second's Keystore
        // cannot open.
        val kept = setOf("sharedpref" to "${MainActivity.TOKENS}.xml", "file" to "jellyfin.toml")
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(
            "the manifest names no rules for Android 12's transfers",
            manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""),
        )
        assertTrue(
            "the manifest names no rules for Android 11's",
            manifest.contains("android:fullBackupContent=\"@xml/backup_rules\""),
        )
        val sections = mapOf(
            "data_extraction_rules" to listOf("device-transfer", "cloud-backup"),
            "backup_rules" to listOf("full-backup-content"),
        )
        for ((rules, wanted) in sections) {
            val excluded = excludes(rules)
            for (section in wanted) {
                val missing = kept - excluded[section].orEmpty()
                assertTrue("res/xml/$rules.xml, $section, carries $missing", missing.isEmpty())
            }
        }
    }

    /** The files each section of the rules [name] (`res/xml/<name>.xml`) excludes, by domain and path. */
    private fun excludes(name: String): Map<String, Set<Pair<String, String>>> {
        val id = context.resources.getIdentifier(name, "xml", context.packageName)
        assertNotEquals("there is no res/xml/$name.xml", 0, id)
        val found = mutableMapOf<String, MutableSet<Pair<String, String>>>()
        val parser = context.resources.getXml(id)
        val open = ArrayDeque<String>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    if (parser.name == "exclude") {
                        val domain = parser.getAttributeValue(null, "domain")
                        val path = parser.getAttributeValue(null, "path")
                        found.getOrPut(open.last()) { mutableSetOf() } += domain to path
                    }
                    open.addLast(parser.name)
                }
                XmlPullParser.END_TAG -> open.removeLast()
            }
        }
        return found
    }

    @Test
    fun a_wrong_password_says_why_and_keeps_nothing() {
        assertEquals(null, signIn(password = "not it"))
        assertEquals("wrong user name or password", model.error)
        assertTrue(preferences.all.isEmpty())
    }

    private companion object {
        /** Why an invented core was refused. */
        const val DAMAGED = "cannot read jellyfin.toml: expected a value"
    }
}
