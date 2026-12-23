package org.bobine.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bobine.core.CoreException
import org.bobine.core.NextEpisode
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer

/** What the sign-in says once the server ended the session while a title played. */
private const val SIGNED_OUT = "The server ended the session: sign in again."

/**
 * A film or an episode of the server to play: its id, and the version chosen, if one was. [next]:
 * the episode after the one that ended, whose download plays whatever its version. [trailer]: the
 * trailer file the server holds for the film or the series [item] (#245). [playlist]: it is played
 * through a playlist (#237), and these titles come after it, in order; none after the last.
 * [resume]: it starts where the viewer stopped without asking, as the Home's titles in progress
 * do (#284).
 */
data class PlayRequest(
    val item: String,
    val version: String? = null,
    val next: Boolean = false,
    val trailer: Boolean = false,
    val playlist: List<Queued>? = null,
    val resume: Boolean = false,
    val fromStart: Boolean = false,
)

/** Blocks: the playback [request] asks for, a film or an episode at [quality]; a trailer as it is. */
internal fun ServerPlayer.open(request: PlayRequest, quality: Long? = null): ServerPlayback = when {
    request.trailer -> trailer(request.item)
    request.next -> playNext(request.item, request.version, quality)
    else -> play(request.item, request.version, quality)
}

/** A title of a playlist that plays after the one before: its id, and what Next says of it. */
data class Queued(val id: String, val label: String)

/**
 * What the end of [this] offers in its playlist: the title after it, nothing after the last; null
 * outside a playlist, where the series' next episode is offered.
 */
fun PlayRequest.afterThis(): NextEpisode? = playlist?.firstOrNull()?.let { NextEpisode(it.id, it.label) }

/** What plays once Next was pressed at the end of [this]: in a playlist, the title after it. */
fun PlayRequest.following(next: NextEpisode): PlayRequest = when (playlist) {
    null -> PlayRequest(next.id, next.version, next = true)
    else -> PlayRequest(next.id, playlist = playlist.drop(1))
}

/** Where the opening of a film of the server is. */
private sealed interface Opening {
    data object Asking : Opening

    /** [retry]: trying again can help (the server out of reach, a certificate a network swapped). */
    data class Failed(val why: String, val retry: Boolean = true) : Opening

    /** [authorities]: what mpv checks the server's certificate against ([Authorities.forStream]). */
    class Choosing(val playback: ServerPlayback, val choices: List<StartChoice>, val authorities: File?) : Opening

    class Ready(val playback: ServerPlayback, val start: Double, val authorities: File?) : Opening
}

/**
 * Plays [request] from the server: what a film or an episode page calls. A title started elsewhere
 * offers to resume or to start again; the end of an episode offers the next, which plays here (in a
 * playlist, the title after it). A
 * server out of reach offers to try again; one that no longer accepts the token calls [onSignedOut]
 * with why. A title starts at the quality kept for the network it starts on ([metered]: mobile
 * data's, else Wi-Fi's).
 */
@Composable
fun PlayFromServer(
    player: ServerPlayer,
    request: PlayRequest,
    onClose: () -> Unit,
    onRemove: ((String) -> Unit)? = null,
    onSignedOut: (String) -> Unit = {},
    metered: Metered? = null,
) {
    var playing by remember { mutableStateOf(request) }
    // Each try opens the title again, as the first did.
    var tries by remember { mutableIntStateOf(0) }
    key(playing, tries) {
        OpenAndPlay(player, playing, onClose, onNext = { playing = playing.following(it) }, onRemove, onRetry = { tries++ }, onSignedOut, metered)
    }
}

@Composable
private fun OpenAndPlay(
    player: ServerPlayer,
    request: PlayRequest,
    onClose: () -> Unit,
    onNext: (NextEpisode) -> Unit,
    onRemove: ((String) -> Unit)?,
    onRetry: () -> Unit,
    onSignedOut: (String) -> Unit,
    metered: Metered?,
) {
    val context = LocalContext.current
    var opening by remember { mutableStateOf<Opening>(Opening.Asking) }
    LaunchedEffect(request) {
        val opened = runCatching {
            withContext(Dispatchers.IO) {
                val prefs = SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE))
                val quality = startingQuality(prefs, (metered ?: PhoneMetered(context)).now())
                val playback = player.open(request, quality)
                val pem = Authorities.forStream(playback.stream().url)
                val authorities = pem?.let { File(context.filesDir, Authorities.FILE).apply { writeText(it) } }
                when (val start = startWithoutAsking(playback.resumeAt, request.resume)) {
                    null -> Opening.Choosing(playback, startChoices(playback.resumeAt), authorities)
                    else -> Opening.Ready(playback, start, authorities)
                }
            }
        }
        opening = opened.getOrElse { failure ->
            when {
                (failure as? CoreException)?.signedOut == true -> {
                    onSignedOut(failure.message ?: SIGNED_OUT)
                    Opening.Failed(failure.message ?: SIGNED_OUT, retry = false)
                }
                failure is SSLException -> Opening.Failed(UNTRUSTED)
                failure is IOException || (failure as? CoreException)?.unreachable == true -> Opening.Failed(UNREACHABLE)
                else -> Opening.Failed(failure.message ?: "The server could not be asked.", retry = false)
            }
        }
    }
    when (val now = opening) {
        is Opening.Ready -> PlayerScreen(
            PlayerSource.Server(
                now.playback,
                now.start,
                onNext,
                onRemove?.let { { it(request.item) } },
                now.authorities,
                onRetry = onRetry,
                onSignedOut = { onSignedOut(SIGNED_OUT) },
                inPlaylist = request.playlist != null,
                after = request.afterThis(),
            ),
            onClose,
        )
        is Opening.Choosing -> StartScreen(now.playback.title, now.choices, onChoose = { opening = Opening.Ready(now.playback, it.at, now.authorities) }, onClose)
        is Opening.Failed -> {
            BackHandler(onBack = onClose)
            PlayerError(now.why, onBack = onClose, onRetry = onRetry.takeIf { now.retry })
        }
        Opening.Asking -> {
            BackHandler(onBack = onClose)
            PlayerLoading(title = null, onBack = onClose)
        }
    }
}

/** The title, and where it can start: `Resume at 1:12:04` first, `From the start`. */
@Composable
private fun StartScreen(title: String, choices: List<StartChoice>, onChoose: (StartChoice) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Column(
        // The page stays under it: a touch beside the buttons must not reach it.
        Modifier.fillMaxSize().background(Ink).pointerInput(Unit) { detectTapGestures {} }.safeDrawingPadding(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = Cream, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        choices.forEachIndexed { n, choice ->
            if (n == 0) {
                Button(
                    onClick = { onChoose(choice) },
                    modifier = Modifier.testTag("start-choice"),
                    colors = ButtonDefaults.buttonColors(containerColor = Cream, contentColor = Ink),
                ) { Text(choice.label, fontWeight = FontWeight.SemiBold) }
            } else {
                OutlinedButton(
                    onClick = { onChoose(choice) },
                    modifier = Modifier.testTag("start-choice"),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Cream),
                ) { Text(choice.label) }
            }
        }
    }
}
