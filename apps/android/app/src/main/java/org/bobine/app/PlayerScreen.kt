package org.bobine.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.os.Handler
import android.os.Looper
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.NextEpisode
import org.bobine.core.PlayStep
import org.bobine.core.ServerPlayback

private enum class Menu { None, Audio, Subtitles }

/** Controls hide this long after the last touch, while the film plays. */
private const val CONTROLS_SHOWN_MS = 4000L

private val CONTROLS_IN = tween<Float>(200)
private val CONTROLS_OUT = tween<Float>(400)

/** How often the player tells the core what it sees: the core decides what the server is told. */
private const val UPDATE_EVERY_MS = 1000L

/** The last report of a film left goes from here: the screen is gone by the time it is sent. */
private val leaving = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** What the player plays: a file picked on the phone, or a film of the server. */
sealed interface PlayerSource {
    data class File(val uri: Uri) : PlayerSource

    /** [playback] from [start] seconds; [onNext] plays the next episode, by its id. */
    class Server(val playback: ServerPlayback, val start: Double, val onNext: (String) -> Unit) : PlayerSource
}

/** A picked film, full screen, immersive, the screen kept on. Back closes it. */
@Composable
fun PlayerScreen(film: Uri, onClose: () -> Unit) = PlayerScreen(PlayerSource.File(film), onClose)

/** A film, full screen, immersive, the screen kept on. Back closes it. */
@Composable
fun PlayerScreen(source: PlayerSource, onClose: () -> Unit) {
    val context = LocalContext.current
    val player = remember {
        val fonts = File(context.filesDir, "fonts.conf")
        fonts.writeText(MpvOptions.fontsConf(File(context.cacheDir, "fontconfig").path))
        val authorities = File(context.filesDir, Authorities.FILE)
        authorities.writeText(Authorities.pem())
        LibMpv(context.applicationContext, fonts, (source as? PlayerSource.Server)?.playback?.stream()?.header, authorities)
    }
    val playback = remember {
        val prefs = SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE))
        Playback(player, ContentDocuments(context.contentResolver), prefs)
    }
    val server = remember { (source as? PlayerSource.Server)?.let { ServerPlay(playback, it.playback) } }
    val unreadable = { Toast.makeText(context, "This file cannot be opened", Toast.LENGTH_LONG).show() }

    // The server is told where the viewer stopped once, whichever way they leave.
    var left by remember { mutableStateOf(false) }
    val leave = {
        if (server != null && !left) {
            left = true
            val last = playback.tick()
            leaving.launch { server.server.finish(last) }
        }
    }
    val close = {
        leave()
        onClose()
    }

    DisposableEffect(player) {
        player.observe(playback::onProperty, playback::onEvent)
        val activity = context.findActivity()
        // A film is watched in landscape, either way up; the app follows the phone again after.
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            leave()
            player.destroy()
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    BackHandler(onBack = close)

    if (server != null) {
        LaunchedEffect(server) {
            launch { runCatching { withContext(Dispatchers.IO) { server.loadMarked() } } }
            while (!left) {
                delay(UPDATE_EVERY_MS)
                val tick = playback.tick()
                when (val step = withContext(Dispatchers.IO) { server.update(tick) }) {
                    PlayStep.CannotPlay -> {
                        Toast.makeText(context, "This film cannot be played", Toast.LENGTH_LONG).show()
                        close()
                        return@LaunchedEffect
                    }
                    else -> server.apply(step)
                }
            }
        }
    }

    val surface = remember {
        object : SurfaceHolder.Callback {
            private var opened = false

            override fun surfaceCreated(holder: SurfaceHolder) {
                player.attach(holder.surface)
                if (opened) return
                opened = true
                try {
                    when (source) {
                        is PlayerSource.File -> playback.open(source.uri)
                        is PlayerSource.Server -> server?.start(source.start)
                    }
                } catch (e: Exception) {
                    unreadable()
                    close()
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                player.resize(width, height)

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                player.setProperty("pause", "yes")
                player.detach()
            }
        }
    }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                playback.addSubtitle(uri)
            } catch (e: Exception) {
                unreadable()
            }
        }
    }

    val state by playback.state.collectAsState()
    var controls by remember { mutableStateOf(true) }
    var stats by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(Menu.None) }
    var touches by remember { mutableIntStateOf(0) }
    LaunchedEffect(controls, touches, state.paused, menu) {
        if (controls && !state.paused && menu == Menu.None) {
            delay(CONTROLS_SHOWN_MS)
            controls = false
        }
    }

    // The subtitles rise by what the controls cover, in step with their fade in and out.
    var controlsHeight by remember { mutableIntStateOf(0) }
    var pictureHeight by remember { mutableIntStateOf(0) }
    val covered = if (pictureHeight > 0) controlsHeight.toFloat() / pictureHeight else 0f
    val raised by animateFloatAsState(
        targetValue = if (controls) covered else 0f,
        animationSpec = if (controls) CONTROLS_IN else CONTROLS_OUT,
        label = "subtitles above the controls",
    )
    LaunchedEffect(raised) { playback.raiseSubtitles(raised) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // The picture keeps clear of a camera cutout, so no subtitle ever sits under it.
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).onSizeChanged { pictureHeight = it.height }) {
            AndroidView(
                factory = { SurfaceView(it).apply { holder.addCallback(surface) } },
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = {
                        controls = !controls
                        touches++
                    })
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) playback.zoomBy(zoom) }
                },
        )
        AnimatedVisibility(controls, enter = fadeIn(CONTROLS_IN), exit = fadeOut(CONTROLS_OUT)) {
            Controls(
                state = state,
                playback = playback,
                menu = menu,
                onMenu = { menu = it },
                stats = stats,
                onStats = { stats = !stats },
                onAddSubtitle = { subtitlePicker.launch(arrayOf("*/*")) },
                onClose = close,
                onTouch = { touches++ },
                onHeight = { controlsHeight = it },
            )
        }
        val skip = server?.skip(state.position)
        if (skip != null) {
            Offer(skip.label, Modifier.align(Alignment.BottomEnd)) { server?.skipNow() }
        }
        if (server != null && source is PlayerSource.Server) {
            LaunchedEffect(state.loaded) {
                if (state.loaded) runCatching { withContext(Dispatchers.IO) { playback.addServerSubtitles() } }
            }
            var next by remember { mutableStateOf<NextEpisode?>(null) }
            // Gone again once the film plays on: a seek back from the end.
            LaunchedEffect(state.ended) {
                next = if (state.ended) runCatching { withContext(Dispatchers.IO) { server.nextAtTheEnd() } }.getOrNull() else null
            }
            next?.let { episode ->
                Offer("Next: ${episode.label}", Modifier.align(Alignment.BottomEnd)) {
                    leave()
                    source.onNext(episode.id)
                }
            }
        }
        if (stats) {
            Stats(state, Modifier.align(Alignment.CenterStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp))
        }
    }
}

@Composable
private fun Controls(
    state: PlayerState,
    playback: Playback,
    menu: Menu,
    onMenu: (Menu) -> Unit,
    stats: Boolean,
    onStats: () -> Unit,
    onAddSubtitle: () -> Unit,
    onClose: () -> Unit,
    onTouch: () -> Unit,
    onHeight: (Int) -> Unit,
) {
    val scrim = Color.Black.copy(alpha = 0.65f)
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(scrim, Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Action("Close", onClose)
            Box(Modifier.weight(1f))
            Action(state.fitMode.label) {
                onTouch()
                playback.cycleFitMode()
            }
            Box {
                Action("Audio") { onMenu(Menu.Audio) }
                DropdownMenu(expanded = menu == Menu.Audio, onDismissRequest = { onMenu(Menu.None) }) {
                    if (state.audioTracks.isEmpty()) {
                        DropdownMenuItem(text = { Text("No audio track") }, onClick = {}, enabled = false)
                    }
                    state.audioTracks.forEach { track ->
                        Choice(track.label, track.selected) {
                            playback.selectAudio(track.id)
                            onMenu(Menu.None)
                        }
                    }
                }
            }
            Box {
                Action("Subtitles") { onMenu(Menu.Subtitles) }
                DropdownMenu(expanded = menu == Menu.Subtitles, onDismissRequest = { onMenu(Menu.None) }) {
                    Choice("Off", state.subtitleTracks.none { it.selected }) {
                        playback.selectSubtitle(null)
                        onMenu(Menu.None)
                    }
                    state.subtitleTracks.forEach { track ->
                        Choice(track.label, track.selected) {
                            playback.selectSubtitle(track.id)
                            onMenu(Menu.None)
                        }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Add subtitle file") }, onClick = {
                        onMenu(Menu.None)
                        onAddSubtitle()
                    })
                }
            }
            Action("A−") {
                onTouch()
                playback.changeSubtitleSize(-1)
            }
            Text(MpvOptions.number(state.subtitleScale).dropLast(2) + "×", color = Cream, fontSize = 14.sp)
            Action("A+") {
                onTouch()
                playback.changeSubtitleSize(1)
            }
            Action(if (stats) "Stats on" else "Stats") {
                onTouch()
                onStats()
            }
        }

        Box(
            Modifier
                .align(Alignment.Center)
                .size(84.dp)
                .clip(CircleShape)
                .background(scrim)
                .clickable {
                    onTouch()
                    playback.togglePause()
                },
            contentAlignment = Alignment.Center,
        ) {
            PlayPause(state.paused)
        }

        var dragged by remember { mutableStateOf<Float?>(null) }
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .testTag("bottom-controls")
                .fillMaxWidth()
                // Before the padding below: the whole bar, insets included.
                .onSizeChanged { onHeight(it.height) }
                .background(Brush.verticalGradient(listOf(Color.Transparent, scrim)))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val position = dragged?.toDouble() ?: state.position
            Text(clock(position), color = Cream, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
            Slider(
                value = position.toFloat(),
                onValueChange = {
                    dragged = it
                    onTouch()
                },
                onValueChangeFinished = {
                    dragged?.let { playback.seek(it.toDouble()) }
                    dragged = null
                },
                valueRange = 0f..state.duration.toFloat().coerceAtLeast(1f),
                modifier = Modifier.weight(1f),
            )
            Text(clock(state.duration), color = Cream, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

/** A button over the picture, above the controls: Skip intro, the next episode. */
@Composable
private fun Offer(label: String, modifier: Modifier, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(end = 24.dp, bottom = 96.dp)
            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
            .testTag("offer"),
    ) { Text(label, color = Cream, fontSize = 15.sp) }
}

@Composable
private fun Action(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) { Text(label, color = Cream, fontSize = 15.sp) }
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text((if (selected) "✓  " else "    ") + label) }, onClick = onClick)
}

@Composable
private fun PlayPause(paused: Boolean) {
    Canvas(Modifier.size(34.dp)) {
        if (paused) {
            val triangle = Path().apply {
                moveTo(size.width * 0.2f, 0f)
                lineTo(size.width * 0.95f, size.height / 2)
                lineTo(size.width * 0.2f, size.height)
                close()
            }
            drawPath(triangle, Cream)
        } else {
            val bar = Size(size.width * 0.28f, size.height)
            drawRect(Cream, Offset(size.width * 0.12f, 0f), bar)
            drawRect(Cream, Offset(size.width * 0.6f, 0f), bar)
        }
    }
}

/** What the maintainer reads by eye: the decoder in use and the frames lost. */
@Composable
private fun Stats(state: PlayerState, modifier: Modifier) {
    val decoder = when (state.decoder) {
        "", "no" -> "software (no hardware decoder)"
        else -> "${state.decoder} (hardware)"
    }
    val line = Modifier.padding(vertical = 1.dp)
    Column(modifier.background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(8.dp)).padding(12.dp, 8.dp)) {
        Text("Decoder  $decoder", line, color = Cream, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        Text("Video    ${state.videoFormat} ${state.width}×${state.height}", line, color = Cream, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
        Text(
            "Dropped  ${state.droppedFrames} frames, decoder ${state.decoderDroppedFrames}",
            line,
            color = Cream,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private tailrec fun Context.findActivity(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> error("the player runs in an activity")
}
