package org.bobine.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent

/**
 * What opens a trailer hosted elsewhere (#245): an ordinary view of its address, which the phone's
 * own app for it takes (YouTube's, a browser). Nothing of the server goes with it, and Bobine
 * fetches nothing of it. The core offers only `https` pages of YouTube and Vimeo.
 */
fun trailerIntent(address: String): Intent = Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Opens [address] outside the app; false when the phone has nothing that opens it. */
fun openOutside(context: Context, address: String): Boolean = try {
    context.startActivity(trailerIntent(address))
    true
} catch (_: ActivityNotFoundException) {
    false
}
