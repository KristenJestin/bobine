package org.bobine.app

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule every emulator test uses composes as the app does (#265): an effect that comes back
 * from `Dispatchers.IO` resumes on the main thread, and the app recomposes there. On a rule that
 * resumes it on the IO thread, the app recomposed off the main thread now and then, and the slot
 * table broke, ending the whole run.
 */
class ComposeRuleOnTheEmulatorTest : EmulatorTest() {
    @Test
    fun an_effect_back_from_io_recomposes_on_the_main_thread() {
        val offMain = Collections.synchronizedList(mutableListOf<String>())
        val done = AtomicInteger()
        fun onMain(what: String) {
            if (Looper.myLooper() != Looper.getMainLooper()) offMain += "$what on ${Thread.currentThread().name}"
        }
        rule.runOnUiThread {
            rule.activity.setContent {
                var round by remember { mutableIntStateOf(0) }
                onMain("the composition of round $round")
                LaunchedEffect(round) {
                    done.set(round)
                    if (round == ROUNDS) return@LaunchedEffect
                    withContext(Dispatchers.IO) { Thread.sleep(1) }
                    onMain("the resume of round $round")
                    round++
                }
            }
        }
        val finished = runCatching { rule.waitUntil(30_000) { done.get() == ROUNDS } }.isSuccess
        assertEquals("what ran off the main thread", emptyList<String>(), offMain.toList())
        assertTrue("the effect did not come back $ROUNDS times: ${done.get()}", finished)
    }

    private companion object {
        const val ROUNDS = 50
    }
}
