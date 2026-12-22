package org.bobine.app

import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.Downloads

class MainActivity : ComponentActivity() {
    /**
     * The core, over the app's private folder and the tokens sealed by the Keystore: the process's
     * one, which the download workers share ([Phone]).
     */
    val core: BobineCore by lazy { Phone.core(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The plays made offline reach the server as soon as a network is there.
        Syncing.start(this)
        setContent { BobineTheme { App(core, Phone.downloads(this)) } }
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

    /** The Downloads page; [offline] when the server could not be reached. */
    data class OnDownloads(val account: Account, val offline: Boolean) : Gate
}

/**
 * The sign-in, or, signed in, the home; a film playing over both. A user signed in at the last
 * start goes straight past the sign-in, to the downloads when the server cannot be reached.
 * `start` is a film already open: the emulator's tests pass one.
 */
@Composable
fun App(core: BobineCore, downloads: Downloads? = null, start: Uri? = null) {
    var playing by rememberSaveable { mutableStateOf(start) }
    var gate by remember { mutableStateOf<Gate>(Gate.Starting) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(core) {
        val restored = runCatching { withContext(Dispatchers.IO) { core.restore() } }
        gate = restored.fold(
            { account ->
                when {
                    account == null -> Gate.SignIn()
                    opening(downloads) == Opening.DOWNLOADS -> Gate.OnDownloads(account, offline = true)
                    else -> Gate.SignedIn(account)
                }
            },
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
            is Gate.SignedIn -> Home(
                core,
                now.account,
                onOpen = { picker.launch(arrayOf("video/*")) },
                onSignedOut = { notice -> gate = Gate.SignIn(notice) },
                onDownloads = downloads?.let { { gate = Gate.OnDownloads(now.account, offline = false) } },
            )
            is Gate.OnDownloads -> if (downloads != null) {
                val context = LocalContext.current
                val model = remember { DownloadsModel(downloads, scope) { Downloading.start(context) } }
                val back = { gate = Gate.SignedIn(now.account) }
                val retry: () -> Unit = {
                    scope.launch {
                        if (opening(downloads) == Opening.HOME) {
                            Syncing.start(context)
                            back()
                        }
                    }
                }
                if (now.offline) {
                    LaunchedEffect(now) {
                        while (true) {
                            delay(RETRY_EVERY_MS)
                            retry()
                        }
                    }
                }
                DownloadsScreen(model, offline = now.offline, onBack = back.takeUnless { now.offline }, onRetry = retry)
            }
        }
    }
}

/** What the server says of the token: asked once the home shows. */
private sealed interface Check {
    data object Asking : Check

    data object Known : Check

    data class Failed(val why: String) : Check
}

/**
 * Signed in: who, on which server, proved by a call to the server with the token; a film to open
 * from the phone, and Sign out. The libraries come with the next screens (#147, part B).
 */
@Composable
fun Home(
    core: BobineCore,
    account: Account,
    onOpen: () -> Unit,
    onSignedOut: (String?) -> Unit,
    onDownloads: (() -> Unit)? = null,
) {
    var check by remember { mutableStateOf<Check>(Check.Asking) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account) {
        val answer = runCatching { withContext(Dispatchers.IO) { core.whoAmI() } }
        val failure = answer.exceptionOrNull() as? CoreException
        when {
            answer.isSuccess -> check = Check.Known
            failure?.signedOut == true -> {
                runCatching { withContext(Dispatchers.IO) { core.signOut() } }
                onSignedOut(failure.message)
            }
            else -> check = Check.Failed(failure?.message ?: "The server could not be asked.")
        }
    }
    Column(
        Modifier.fillMaxSize().background(Ink).safeDrawingPadding(),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Image(painterResource(R.drawable.mark), contentDescription = "Bobine", Modifier.size(44.dp))
        Text(account.userName, color = Cream, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Text("Signed in to ${account.serverName}", color = Muted, fontSize = 14.sp)
        Crossfade(check, label = "check") { now ->
            val (line, color) = when (now) {
                Check.Asking -> "Asking the server…" to Muted
                Check.Known -> "The server knows you." to Cream
                is Check.Failed -> now.why to Danger
            }
            Text(line, color = color, fontSize = 13.sp, modifier = Modifier.testTag("check"))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onOpen,
                colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Ink),
            ) { Text("Open a file", fontWeight = FontWeight.SemiBold) }
            if (onDownloads != null) {
                OutlinedButton(
                    onClick = onDownloads,
                    modifier = Modifier.testTag("downloads-page"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                ) { Text("Downloads") }
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val out = runCatching { withContext(Dispatchers.IO) { core.signOut() } }
                        if (out.isFailure) Log.i("Bobine", "signing out failed")
                        onSignedOut(null)
                    }
                },
                modifier = Modifier.testTag("sign-out"),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
            ) { Text("Sign out") }
        }
    }
}
