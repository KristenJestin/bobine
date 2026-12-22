package org.bobine.app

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
import org.bobine.core.ServerPlayback
import org.bobine.core.ServerPlayer

/** What a server whose certificate the phone does not trust says. */
private const val UNTRUSTED = "The phone does not trust this server's certificate."

/** A film or an episode of the server to play: its id, and the version chosen, if one was. */
data class PlayRequest(val item: String, val version: String? = null)

/** Where the opening of a film of the server is. */
private sealed interface Opening {
    data object Asking : Opening

    data class Failed(val why: String) : Opening

    /** [authorities]: what mpv checks the server's certificate against ([Authorities.forStream]). */
    class Choosing(val playback: ServerPlayback, val choices: List<StartChoice>, val authorities: File?) : Opening

    class Ready(val playback: ServerPlayback, val start: Double, val authorities: File?) : Opening
}

/**
 * Plays [request] from the server: what a film or an episode page calls. A title started elsewhere
 * offers to resume or to start again; the end of an episode offers the next, which plays here.
 */
@Composable
fun PlayFromServer(player: ServerPlayer, request: PlayRequest, onClose: () -> Unit, onRemove: ((String) -> Unit)? = null) {
    var playing by remember { mutableStateOf(request) }
    key(playing) { OpenAndPlay(player, playing, onClose, onNext = { playing = PlayRequest(it) }, onRemove) }
}

@Composable
private fun OpenAndPlay(player: ServerPlayer, request: PlayRequest, onClose: () -> Unit, onNext: (String) -> Unit, onRemove: ((String) -> Unit)?) {
    val context = LocalContext.current
    var opening by remember { mutableStateOf<Opening>(Opening.Asking) }
    LaunchedEffect(request) {
        val opened = runCatching {
            withContext(Dispatchers.IO) {
                val playback = player.play(request.item, request.version)
                val pem = Authorities.forStream(playback.stream().url)
                val authorities = pem?.let { File(context.filesDir, Authorities.FILE).apply { writeText(it) } }
                val choices = startChoices(playback.resumeAt)
                if (choices.isEmpty()) Opening.Ready(playback, 0.0, authorities) else Opening.Choosing(playback, choices, authorities)
            }
        }
        opening = opened.getOrElse { failure ->
            Opening.Failed(
                when (failure) {
                    is SSLException -> UNTRUSTED
                    is IOException -> "The server cannot be reached."
                    else -> failure.message ?: "The server could not be asked."
                },
            )
        }
    }
    when (val now = opening) {
        is Opening.Ready -> PlayerScreen(PlayerSource.Server(now.playback, now.start, onNext, onRemove?.let { { it(request.item) } }, now.authorities), onClose)
        is Opening.Choosing -> StartScreen(now.playback.title, now.choices, onChoose = { opening = Opening.Ready(now.playback, it.at, now.authorities) }, onClose)
        is Opening.Failed -> {
            BackHandler(onBack = onClose)
            PlayerError(now.why, onBack = onClose)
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
