package org.bobine.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.KeystoreSealer
import org.bobine.core.RustCore
import org.bobine.core.SealedTokens

class MainActivity : ComponentActivity() {
    /**
     * The core, over the app's private folder and the tokens sealed by the Keystore; refused, the
     * sign-in says why instead of the app crashing at every start.
     */
    val core: BobineCore by lazy {
        RustCore.open(this, SealedTokens(getSharedPreferences(TOKENS, Context.MODE_PRIVATE), KeystoreSealer()))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is dark whatever the phone's theme: the bars' clock and icons are light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent { BobineTheme { App(core) } }
    }

    companion object {
        /** The preferences that hold the sealed tokens, and nothing else. */
        const val TOKENS = "tokens"
    }
}

/** Where the app is: finding the last session, signing in, or signed in. */
private sealed interface Gate {
    data object Starting : Gate

    data class SignIn(val notice: String? = null) : Gate

    data class SignedIn(val account: Account) : Gate

    /**
     * The server is told the session ends (it may take its time): nothing of the account can be
     * opened meanwhile, and the sign-in waits until it is over, so a new sign-in cannot race it.
     */
    data class SigningOut(val account: Account) : Gate
}

/**
 * The sign-in, or, signed in, the browser (the Home and what it opens); a film playing over both.
 * A user signed in at the last start goes straight past the sign-in, the Home proving the token
 * with the server. `start` is a film already open: the emulator's tests pass one.
 */
@Composable
fun App(core: BobineCore, start: Uri? = null) {
    var playing by rememberSaveable { mutableStateOf(start) }
    var gate by remember { mutableStateOf<Gate>(Gate.Starting) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    LaunchedEffect(core) {
        val restored = runCatching { withContext(Dispatchers.IO) { core.restore() } }
        gate = restored.fold(
            { account -> account?.let { Gate.SignedIn(it) } ?: Gate.SignIn() },
            { failure -> Gate.SignIn((failure as? CoreException)?.message) },
        )
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) playing = uri
    }
    val film = playing
    if (film != null) {
        key(film) { PlayerScreen(film, onClose = { playing = null }) }
        return
    }
    AnimatedContent(
        targetState = gate,
        transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.96f)) togetherWith fadeOut() },
        contentKey = { it::class },
        label = "gate",
    ) { now ->
        when (now) {
            Gate.Starting -> Box(Modifier.fillMaxSize().background(Ink))
            is Gate.SignIn -> {
                val model = remember { SignInModel(core, scope).apply { error = now.notice; start() } }
                SignInScreen(model, onSignedIn = { gate = Gate.SignedIn(it) })
            }
            is Gate.SignedIn -> Browser(
                core,
                now.account,
                onOpenFile = { picker.launch(arrayOf("video/*")) },
                onSignOut = {
                    gate = Gate.SigningOut(now.account)
                    scope.launch {
                        val failure = runCatching { withContext(Dispatchers.IO) { core.signOut() } }.exceptionOrNull()
                        if (failure == null) {
                            withContext(Dispatchers.IO) { Images.forget(context.cacheDir) }
                            gate = Gate.SignIn()
                        } else {
                            // Not saved, the next start would sign back in: still signed in, and why.
                            Log.i("Bobine", "signing out failed")
                            val why = (failure as? CoreException)?.message ?: "Signing out failed."
                            Toast.makeText(context, why, Toast.LENGTH_LONG).show()
                            gate = Gate.SignedIn(now.account)
                        }
                    }
                },
                // The server no longer accepts the token: it is forgotten, and the sign-in says why.
                onSignedOut = { why ->
                    // Several pages may say it at once: once is enough.
                    if (gate is Gate.SignedIn) {
                        gate = Gate.SigningOut(now.account)
                        scope.launch {
                            runCatching { withContext(Dispatchers.IO) { core.signOut() } }
                            withContext(Dispatchers.IO) { Images.forget(context.cacheDir) }
                            gate = Gate.SignIn(why)
                        }
                    }
                },
            )
            is Gate.SigningOut -> SigningOut()
        }
    }
}

/** Says the sign-out is under way, over the dark ground: nothing to tap meanwhile. */
@Composable
private fun SigningOut() {
    Column(
        Modifier.fillMaxSize().background(Ink),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = Cream, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
        Text("Signing out…", color = Muted, fontSize = 14.sp)
    }
}
