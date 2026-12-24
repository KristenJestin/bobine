package org.bobine.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.Account
import org.bobine.core.BobineCore
import org.bobine.core.CoreException
import org.bobine.core.Downloads
import org.bobine.core.ServerPlayer

class MainActivity : ComponentActivity() {
    /**
     * The core, over the app's private folder and the tokens sealed by the Keystore; refused, the
     * sign-in says why instead of the app crashing at every start. Made at each start, the
     * downloads following it ([Phone]).
     */
    val core: BobineCore by lazy { Phone.open(this) }

    /** A notification of new episodes tapped, until the browser opened it. */
    private var tapped by mutableStateOf<EpisodesTap?>(null)

    /** A notification of the downloads tapped, until the browser opened them (#294). */
    private var downloadsTapped by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is dark whatever the phone's theme: the bars' clock and icons are light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // The plays made offline reach the server as soon as a network is there, also when the app
        // is left, and killed, in the middle of one.
        Syncing.start(this)
        lifecycle.addObserver(SyncOnLeaving(applicationContext))
        // The installer's page opens from this activity, while it is in front (#321).
        lifecycle.addObserver(Updates.follow(this))
        tapped = EpisodesTap.opening(intent, savedInstanceState)
        // Rebuilt by the system, the activity gets its first intent again: the pages kept stay.
        downloadsTapped = savedInstanceState == null && DownloadsTap.opens(intent)
        // The logo draws itself at a start from the icon only (#313).
        val logo = StartLogo.plays(
            rebuilt = savedInstanceState != null,
            launcher = intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER),
            tapped = tapped != null || downloadsTapped,
            film = intent?.data != null,
            animations = StartLogo.animations(),
        )
        setContent {
            BobineTheme {
                App(
                    core,
                    Phone.downloads(this),
                    tap = tapped,
                    onTapped = { tapped = null },
                    downloadsTap = downloadsTapped,
                    onDownloadsTapped = { downloadsTapped = false },
                    logo = logo,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        EpisodesTap.from(intent)?.let { tapped = it }
        if (DownloadsTap.opens(intent)) downloadsTapped = true
    }

    companion object {
        /** The preferences that hold the sealed tokens, and nothing else. */
        const val TOKENS = "tokens"
    }
}

/** Where the app is: finding the last session, signing in, or signed in. */
internal sealed interface Gate {
    data object Starting : Gate

    data class SignIn(val notice: String? = null) : Gate

    /**
     * Signed in: the browser and its bar (#238); [offline] when the server could not be reached,
     * [asking] while the start still waits for its answer.
     */
    data class SignedIn(val account: Account, val offline: Boolean = false, val asking: Boolean = false, val start: HomeStart? = null) : Gate

    /**
     * The server is told the session ends (it may take its time): nothing of the account can be
     * opened meanwhile, and the sign-in waits until it is over, so a new sign-in cannot race it.
     */
    data class SigningOut(val account: Account) : Gate
}

/**
 * The sign-in, or, signed in, the browser (the Home and what it opens); a film playing over both.
 * A user signed in at the last start goes straight past the sign-in, the Home proving the token
 * with the server, or the Downloads page when the server cannot be reached. `start` is a film
 * already open: the emulator's tests pass one.
 */
@Composable
fun App(
    core: BobineCore,
    downloads: Downloads? = null,
    start: Uri? = null,
    player: ServerPlayer? = core as? ServerPlayer,
    tap: EpisodesTap? = null,
    onTapped: () -> Unit = {},
    /** A notification of the downloads tapped, until the browser opened them ([onDownloadsTapped]). */
    downloadsTap: Boolean = false,
    onDownloadsTapped: () -> Unit = {},
    /** The logo draws itself over the page loading under it, then takes its place there (#313). */
    logo: Boolean = false,
) {
    val startLogo = remember { if (logo) StartLogoState() else null }
    val logoOver = startLogo == null || startLogo.over
    var playing by rememberSaveable { mutableStateOf(start) }
    var fromServer by remember { mutableStateOf<PlayRequest?>(null) }
    var played by remember { mutableIntStateOf(0) }
    var gate by remember { mutableStateOf<Gate>(Gate.Starting) }
    // A downloaded title plays from its file, online too; with no server, its play asks nothing of it.
    val plays = remember(player, downloads) {
        downloads?.let { LocalFirst(player, it) { (gate as? Gate.SignedIn)?.offline == true } } ?: player
    }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Signed in with the server there: offline, or not known yet, nothing is checked nor downloaded.
    val signedIn = (gate as? Gate.SignedIn)?.let { !it.offline && !it.asking } == true
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    // A queue left waiting (signed out, its work ended) starts again once signed in.
    LaunchedEffect(signedIn) {
        if (signedIn) EpisodeChecks.start(context)
        if (signedIn && downloads != null) Downloading.startIfQueued(context, downloads)
    }
    // The system's question waits for the logo's end (#313).
    LaunchedEffect(signedIn, logoOver) {
        if (signedIn && logoOver && NotificationQuestion.shouldAsk(context)) {
            NotificationQuestion.asked(context)
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // The watched downloads past their days go at each start, the server there or not (#299).
    val inside = gate is Gate.SignedIn
    LaunchedEffect(inside) { if (inside) WatchedRemoval.atStart(context) }
    LaunchedEffect(core) {
        val restored = runCatching { withContext(Dispatchers.IO) { core.restore() } }
        val account = restored.getOrNull()
        // Only while the start still asks: a session ended meanwhile has gone to the sign-in.
        val starting = { gate is Gate.Starting || (gate as? Gate.SignedIn)?.asking == true }
        val next = when {
            restored.isFailure -> Gate.SignIn((restored.exceptionOrNull() as? CoreException)?.message)
            account == null -> Gate.SignIn()
            // The Home asked at once, beside whether the server answers (#324).
            else -> landing(account, downloads, start = HomeStart.asked(core, scope)) { if (starting()) gate = it }
        }
        if (starting()) gate = next
    }
    // An update waits for the film to be closed: installing closes the app (#328).
    val watching = playing != null || fromServer != null
    DisposableEffect(watching) {
        Updates.watching(watching)
        onDispose { Updates.watching(false) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) playing = uri
    }
    // The player opens over the pages, which stay composed under it: closing it comes back to the
    // page it was started from, as it was.
    Box(Modifier.fillMaxSize()) {
        val film = playing
        // A file opened before anyone signed in plays alone: the sign-in's field would take the keyboard.
        if (film == null || gate is Gate.SignedIn) {
            // The title playing is not removed under the viewer from its page (#298).
            CompositionLocalProvider(LocalPlaying provides fromServer?.item, LocalStartLogo provides startLogo) {
                Gates(core, downloads, gate, { gate = it }, scope, onOpenFile = { picker.launch(arrayOf("video/*")) }, onPlay = { fromServer = it }, played = played, tap = tap, onTapped = onTapped, downloadsTap = downloadsTap, onDownloadsTapped = onDownloadsTapped)
            }
        }
        if (startLogo != null && !logoOver) {
            StartLogoOver(startLogo)
            // Back skips it: registered again after each new page's own Back, so it comes first.
            key(gate::class) { BackHandler { startLogo.over = true } }
        }
        val request = fromServer
        if (film != null) {
            key(film) { PlayerScreen(film, onClose = { playing = null }) }
        } else if (request != null && plays != null) {
            key(request) {
                PlayFromServer(
                    plays,
                    request,
                    onClose = {
                        fromServer = null
                        played++
                    },
                    onSignedOut = { why ->
                        fromServer = null
                        (gate as? Gate.SignedIn)?.let { sessionEnded(core, context, scope, it.account, why) { next -> gate = next } }
                    },
                    onRemove = downloads?.let { kept ->
                        { id: String ->
                            scope.launch(Dispatchers.IO) { runCatching { kept.remove(id) } }
                            Unit
                        }
                    },
                )
            }
        }
    }
}

/** The server no longer accepts the token of [account]: it is forgotten, and the sign-in says [why]. */
private fun sessionEnded(core: BobineCore, context: Context, scope: CoroutineScope, account: Account, why: String, onGate: (Gate) -> Unit) {
    onGate(Gate.SigningOut(account))
    Downloading.stop(context)
    EpisodeChecks.stop(context)
    scope.launch {
        runCatching { withContext(Dispatchers.IO) { core.signOut() } }
        withContext(Dispatchers.IO) { afterSignOut(context) }
        onGate(Gate.SignIn(why))
    }
}

@Composable
private fun Gates(
    core: BobineCore,
    downloads: Downloads?,
    gate: Gate,
    onGate: (Gate) -> Unit,
    scope: CoroutineScope,
    onOpenFile: () -> Unit,
    onPlay: (PlayRequest) -> Unit,
    played: Int,
    tap: EpisodesTap?,
    onTapped: () -> Unit,
    downloadsTap: Boolean,
    onDownloadsTapped: () -> Unit,
) {
    val context = LocalContext.current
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
                SignInScreen(model, onSignedIn = { onGate(Gate.SignedIn(it)) })
            }
            is Gate.SignedIn -> CompositionLocalProvider(LocalDownloads provides downloads) {
                var leaving by remember { mutableStateOf(false) }
                // The server asked again: the app as it was, online once it answers; says whether it did.
                val retry: suspend () -> Boolean = {
                    val back = opening(downloads) == StartsOn.HOME
                    if (back) {
                        Syncing.start(context)
                        onGate(Gate.SignedIn(now.account))
                    }
                    back
                }
                if (now.offline && !now.asking) {
                    LaunchedEffect(now) {
                        while (true) {
                            delay(RETRY_EVERY_MS)
                            retry()
                        }
                    }
                }
                val signingOut = remember(now.account) {
                    SignOutModel(downloads, scope) { remove ->
                        onGate(Gate.SigningOut(now.account))
                        // The download running stops; the queue starts again at the next sign-in.
                        Downloading.stop(context)
                        EpisodeChecks.stop(context)
                        scope.launch {
                            // Removed while the session holds: the files go with the account.
                            if (remove && downloads != null) removeAll(downloads)
                            val failure = runCatching { withContext(Dispatchers.IO) { core.signOut() } }.exceptionOrNull()
                            if (failure == null) {
                                withContext(Dispatchers.IO) { afterSignOut(context) }
                                onGate(Gate.SignIn())
                            } else {
                                // Not saved, the next start would sign back in: still signed in, and why.
                                Log.i("Bobine", "signing out failed")
                                val why = (failure as? CoreException)?.message ?: "Signing out failed."
                                Toast.makeText(context, why, Toast.LENGTH_LONG).show()
                                onGate(now)
                            }
                        }
                    }
                }
                SignOutQuestion(signingOut)
                Browser(
                    core,
                    now.account,
                    onOpenFile = onOpenFile,
                    onSignOut = signingOut::ask,
                    // The server no longer accepts the token: it is forgotten, and the sign-in says why.
                    onSignedOut = { why ->
                        // Several pages may say it at once, before the gate has changed: once is enough.
                        if (!leaving) {
                            leaving = true
                            sessionEnded(core, context, scope, now.account, why, onGate)
                        }
                    },
                    onPlay = onPlay,
                    played = played,
                    tap = tap,
                    onTapped = onTapped,
                    downloadsTap = downloadsTap,
                    onDownloadsTapped = onDownloadsTapped,
                    downloads = downloads,
                    offline = now.offline,
                    asking = now.asking,
                    onRetry = retry,
                    start = now.start,
                )
            }
            is Gate.SigningOut -> SigningOut()
        }
    }
}

/**
 * Where a start signed in as [account] lands: the Home when the server answers, else the
 * downloads. A server that does not answer can take 15 s: the Home kept at the last start
 * ([HomeStart.kept], #324) shows at once meanwhile; with none, past a moment, the downloads [show]
 * meanwhile, so the phone shows what it can play instead of a black screen.
 */
internal suspend fun landing(account: Account, downloads: Downloads?, io: CoroutineDispatcher = Dispatchers.IO, start: HomeStart? = null, show: (Gate) -> Unit): Gate =
    coroutineScope {
        val kept = start?.kept != null
        if (kept) show(Gate.SignedIn(account, asking = true, start = start))
        // A server that answers at once goes straight to the Home, with no glimpse of the downloads.
        val meanwhile = if (downloads == null || kept) null else launch {
            delay(ASKING_SHOWS_AFTER_MS)
            show(Gate.SignedIn(account, offline = true, asking = true, start = start))
        }
        val where = opening(downloads, io)
        meanwhile?.cancel()
        Gate.SignedIn(account, offline = where == StartsOn.DOWNLOADS, start = start)
    }

/** How long a start waits for the server before it shows the downloads meanwhile. */
const val ASKING_SHOWS_AFTER_MS = 600L

/** Says the sign-out is under way, over the dark ground: nothing to tap meanwhile. */
@Composable
private fun SigningOut() {
    Column(
        Modifier.fillMaxSize().background(Ink),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The mark waits (#346), still with the phone's animations off.
        val animations = StartLogo.animations()
        val seconds = reelSeconds(animations)
        Reel({ if (animations) waitingPose(seconds.floatValue) else ReelPose() }, 56.dp, Modifier.testTag("signing-out-mark"))
        Text("Signing out…", color = Muted, fontSize = 14.sp)
    }
}
