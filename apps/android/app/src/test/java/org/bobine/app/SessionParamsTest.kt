package org.bobine.app

import android.content.Context
import android.content.pm.PackageInstaller.SessionParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The installer's session asks for no window where Android has it (#328), on Android's own classes. */
@RunWith(RobolectricTestRunner::class)
class SessionParamsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    @Config(sdk = [34])
    fun from_android_12_the_session_asks_for_no_window() {
        val params = SessionParams(SessionParams.MODE_FULL_INSTALL)
        assertTrue("asked", quietly(params))
        // Android keeps it in a hidden field of the parameters.
        val asked = SessionParams::class.java.getDeclaredField("requireUserAction").apply { isAccessible = true }
        assertEquals(SessionParams.USER_ACTION_NOT_REQUIRED, asked.getInt(params))
        assertTrue("the card says the app closes", SessionInstaller(context).quiet)
    }

    @Test
    @Config(sdk = [30])
    fun on_android_10_and_11_nothing_is_called() {
        // There, setRequireUserAction does not exist: a call would throw.
        assertFalse(quietly(SessionParams(SessionParams.MODE_FULL_INSTALL)))
        assertFalse("the card says Android asks", SessionInstaller(context).quiet)
    }
}
