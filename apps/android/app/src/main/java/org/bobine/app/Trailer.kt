package org.bobine.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.bobine.core.Trailer

/**
 * What opens a trailer hosted elsewhere (#245): an ordinary view of its address, which the phone's
 * own app for it takes (YouTube's, a browser). Nothing of the server goes with it, and Bobine
 * fetches nothing of it. The core offers only `https` pages of YouTube and Vimeo.
 */
fun trailerIntent(address: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(address))
    .addCategory(Intent.CATEGORY_BROWSABLE)
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Opens [address] outside the app; false when the phone has nothing that opens it. */
fun openOutside(context: Context, address: String): Boolean = try {
    context.startActivity(trailerIntent(address))
    true
} catch (_: ActivityNotFoundException) {
    false
}

/**
 * Trailer, beside a page's other actions: the server's plays in the app's player, one elsewhere
 * opens in the phone's app for it.
 */
@Composable
internal fun TrailerAction(id: String, trailer: Trailer, modifier: Modifier = Modifier) {
    val play = LocalPlay.current
    val context = LocalContext.current
    IconAction("Trailer", TRAILER_ICON, null, "trailer", modifier) {
        when (trailer) {
            Trailer.Server -> play(PlayRequest(id, trailer = true))
            is Trailer.Web -> openOutside(context, trailer.address)
        }
    }
}
