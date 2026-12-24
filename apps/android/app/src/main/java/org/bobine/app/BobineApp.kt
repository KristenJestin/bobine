package org.bobine.app

import android.app.Application

/** The app's process: its last crash is kept from its first line on (#334). */
class BobineApp : Application() {
    override fun onCreate() {
        Crashes.install(this)
        super.onCreate()
        // A native crash or a freeze of a process before, as Android recorded it.
        Crashes.readAndroid(this)
    }
}
