package org.bobine.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import java.io.IOException
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.bobine.core.SealedTokens
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/**
 * The last crash (#334): kept as the app closes, or read from Android's record at the next start,
 * shown by the Settings, shared or deleted by the viewer only, and nothing private in it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val zone = TimeZone.getDefault()

    @Before
    fun start() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Crashes.forget(context)
    }

    @After
    fun end() {
        TimeZone.setDefault(zone)
    }

    /** What the tests' crashes say of the app and the phone. */
    private val about = About("0.5.0 (1234)", "Invented Phone 7", "15 (API 35)")

    /** 2026-12-24 10:42 UTC. */
    private val christmasEve = Date(1_798_108_920_000L)

    @Test
    fun an_uncaught_exception_is_kept_with_its_causes_and_android_still_closes_the_app() {
        val closed = mutableListOf<Throwable>()
        val handler = Crashes.handler(context, Thread.UncaughtExceptionHandler { _, error -> closed += error })
        val first = IllegalArgumentException("the first one")
        handler.uncaughtException(Thread.currentThread(), first)
        val error = IllegalStateException("the player gave up", IOException("the socket closed"))
        handler.uncaughtException(Thread.currentThread(), error)

        assertEquals("Android's handler is not called with each crash", listOf(first, error), closed)
        val kept = Crashes.file(context).readText()
        assertTrue(kept, kept.lines().first().startsWith("Date: "))
        assertTrue(kept, kept.contains("\nBobine: "))
        assertTrue(kept, kept.contains("\nPhone: "))
        assertTrue(kept, kept.contains("\nAndroid: "))
        assertTrue(kept, kept.contains("java.lang.IllegalStateException: the player gave up"))
        assertTrue(kept, kept.contains("Caused by: java.io.IOException: the socket closed"))
        assertTrue(kept, kept.contains("\tat org.bobine.app.CrashesTest."))
        assertFalse("the crash before is still there: $kept", kept.contains("the first one"))
    }

    @Test
    fun the_report_says_the_date_the_version_the_phone_and_android() {
        val text = Crashes.report(christmasEve, about, "An uncaught exception", "java.lang.Error: boom")
        assertEquals(
            listOf("Date: 2026-12-24 10:42", "Bobine: 0.5.0 (1234)", "Phone: Invented Phone 7", "Android: 15 (API 35)", "What: An uncaught exception", "", "java.lang.Error: boom"),
            text.trimEnd().lines(),
        )
    }

    @Test
    fun a_cause_that_loops_is_written_once() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        val trace = Crashes.trace(a)
        assertEquals(trace, 1, Regex("Caused by: java.lang.RuntimeException: b").findAll(trace).count())
        assertTrue(trace, trace.startsWith("java.lang.RuntimeException: a\n"))
    }

    @Test
    fun the_next_start_shows_the_last_crash_in_the_settings_and_none_without_one() {
        assertNull("a line with no crash", page().lastCrash)
        Crashes.keep(context, Crashes.report(christmasEve, about, "An uncaught exception", "java.lang.Error: boom"))
        assertEquals("2026-12-24 10:42", Crashes.date(context))
        assertEquals("2026-12-24 10:42", page().lastCrash)
    }

    @Test
    fun share_hands_one_text_file_to_android() {
        assertFalse("shared with no crash", Crashes.share(context))
        Crashes.keep(context, Crashes.report(christmasEve, about, "An uncaught exception", "java.lang.Error: boom"))
        assertTrue("not shared", Crashes.share(context))

        val chooser = shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity
        assertNotNull("nothing was started", chooser)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        val uri = send.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java)!!
        assertEquals("content", uri.scheme)
        assertEquals("${context.packageName}.crashes", uri.authority)
        assertEquals(Crashes.FILE, uri.lastPathSegment)
        assertTrue("the file cannot be read by the app it goes to", send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("not one file", 1, send.clipData?.itemCount)
    }

    @Test
    fun delete_removes_the_file_and_the_line() {
        Crashes.keep(context, Crashes.report(christmasEve, about, "An uncaught exception", "java.lang.Error: boom"))
        val settings = page()
        assertNotNull(settings.lastCrash)
        settings.deleteCrash()
        assertNull("the line stays", settings.lastCrash)
        assertFalse("the file stays", Crashes.file(context).exists())
        assertNull(page().lastCrash)
    }

    @Test
    fun an_address_a_token_and_an_id_in_a_message_are_not_in_the_file() {
        val secrets = listOf(
            "https://jellyfin.example.org:8920/Videos/stream?api_key=fa4e70ce0b5e4f2c9d1a7b3e8c6d2f10",
            "jellyfin.example.org",
            "192.168.1.20",
            "fe80::1c2b:3a4d:5e6f:7081",
            "nas:8096",
            "fa4e70ce0b5e4f2c",
            "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0",
            "eyJhbGciOiJIUzI1NiJ9xQ7Zk2Lp",
            "correct-horse",
            "/storage/emulated/0/Android/data/org.bobine.app/files/downloads/Amber Fields (2021)/film.mkv",
            "zoe@example.org",
        )
        val error = IllegalStateException(
            "could not open ${secrets[0]} on ${secrets[1]} (${secrets[2]}, [${secrets[3]}], ${secrets[4]}) for item ${secrets[5]}",
            IOException("session ${secrets[6]} token ${secrets[7]} password=${secrets[8]} file ${secrets[9]} mail ${secrets[10]}"),
        )
        Crashes.handler(context, Thread.UncaughtExceptionHandler { _, _ -> }).uncaughtException(Thread.currentThread(), error)
        val kept = Crashes.file(context).readText()
        secrets.forEach { assertFalse("$it is in the file:\n$kept", kept.contains(it)) }
        listOf("example", "Amber Fields", "zoe", "2f10", "8096").forEach { assertFalse("$it is in the file:\n$kept", kept.contains(it)) }
        // What says what went wrong stays.
        assertTrue(kept, kept.contains("java.lang.IllegalStateException: could not open"))
        assertTrue(kept, kept.contains("Caused by: java.io.IOException: session"))
    }

    @Test
    fun what_says_what_went_wrong_is_kept() {
        assertEquals(
            "Attempt to invoke virtual method 'int java.lang.String.length()' on a null object reference",
            scrub("Attempt to invoke virtual method 'int java.lang.String.length()' on a null object reference"),
        )
        assertEquals("Index 3 out of bounds for length 2", scrub("Index 3 out of bounds for length 2"))
        assertEquals("Jellyfin 10.10.7 answered 404", scrub("Jellyfin 10.10.7 answered 404"))
    }

    @Test
    fun a_crash_while_writing_the_crash_changes_nothing() {
        // The folder is a file: nothing can be written there.
        val folder = Crashes.file(context).parentFile!!
        folder.deleteRecursively()
        folder.writeText("not a folder")
        try {
            val closed = mutableListOf<Throwable>()
            val error = IllegalStateException("boom")
            Crashes.handler(context, Thread.UncaughtExceptionHandler { _, it -> closed += it }).uncaughtException(Thread.currentThread(), error)
            assertEquals("Android's handler is not called as it would have been", listOf<Throwable>(error), closed)

            // A writer that throws, too.
            val again = mutableListOf<Throwable>()
            KeepsCrash(Thread.UncaughtExceptionHandler { _, it -> again += it }) { _, _ -> throw OutOfMemoryError("no room") }.uncaughtException(Thread.currentThread(), error)
            assertEquals(listOf<Throwable>(error), again)
        } finally {
            folder.delete()
        }
    }

    @Test
    fun a_native_crash_of_the_player_is_in_the_settings_at_the_next_start() {
        val manager = context.getSystemService(ActivityManager::class.java)
        shadowOf(manager).addApplicationExitInfo(
            ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.packageName)
                .setReason(ApplicationExitInfo.REASON_CRASH_NATIVE)
                .setTimestamp(christmasEve.time)
                .setDescription("crash in libmpv.so reading http://192.168.1.20:8096/Videos/0f1e2d3c4b5a69788796a5b4c3d2e1f0")
                .build(),
        )
        Crashes.readAndroid(context)
        assertEquals("2026-12-24 10:42", page().lastCrash)
        val kept = Crashes.file(context).readText()
        assertTrue(kept, kept.contains("What: A native crash"))
        assertTrue(kept, kept.contains("crash in libmpv.so"))
        assertFalse(kept, kept.contains("192.168.1.20") || kept.contains("0f1e2d3c4b5a69788796a5b4c3d2e1f0"))

        // Read once: deleted, it does not come back at the start after.
        Crashes.forget(context)
        Crashes.readAndroid(context)
        assertNull(page().lastCrash)
    }

    @Test
    fun only_a_native_crash_or_a_freeze_not_seen_yet_is_kept_from_androids_record() {
        val exits = listOf(
            Exit(ApplicationExitInfo.REASON_CRASH, 50, "kept by the app itself"),
            Exit(ApplicationExitInfo.REASON_ANR, 40, "not responding"),
            Exit(ApplicationExitInfo.REASON_CRASH_NATIVE, 30, "native"),
            Exit(ApplicationExitInfo.REASON_USER_REQUESTED, 60, "swiped away"),
        )
        assertEquals(exits[1], Crashes.toKeep(exits, seen = 0))
        assertEquals(null, Crashes.toKeep(exits, seen = 40))
        assertEquals(exits[1], Crashes.toKeep(exits, seen = 35))
    }

    @Test
    fun signing_out_removes_the_file() {
        Crashes.keep(context, Crashes.report(christmasEve, about, "An uncaught exception", "java.lang.Error: boom"))
        afterSignOut(context)
        assertFalse("the file stays after the sign-out", Crashes.file(context).exists())
    }

    /** The Settings' model, at a start. */
    private fun page() = SettingsModel(
        context,
        FakeCore(SealedTokens(context.getSharedPreferences("tokens-test", Context.MODE_PRIVATE), FakeSealer())),
        SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE)),
        null,
        CoroutineScope(Dispatchers.Unconfined),
        io = Dispatchers.Unconfined,
    )
}
