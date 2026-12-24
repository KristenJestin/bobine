package org.bobine.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bobine.core.NextEpisode
import org.bobine.core.PlayStep
import org.bobine.core.ServerPlayback
import org.bobine.core.Thumbnails

private enum class Panel { None, Tracks, Settings }

/** Controls hide this long after the last touch, while the film plays. */
private const val CONTROLS_SHOWN_MS = 3000L

/** How long a picture known without mpv saying it plays waits before it shows. */
private const val FIRST_PICTURE_WAIT_MS = 3000L

/** How long the player waits for the screen to lie down before it makes mpv's surface anyway. */
private const val TURN_WAIT_MS = 5000L

/** What −10, +10 and a double tap on either half of the picture skip, in seconds. */
private const val SKIP_SECONDS = 10.0

/** The speeds the settings offer. */
private val SPEEDS = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 2.0)

private val CONTROLS_IN = tween<Float>(200)
private val CONTROLS_OUT = tween<Float>(400)

/** The panels' ground, as the desktop's: near black, a little see-through. */
private val PanelGround = Color(0xF20E0E10)

/** How long the session waits after a change before it says where the film is: mpv lands a seek. */
private const val SESSION_SETTLES_MS = 300L

/** How often the player tells the core what it sees: the core decides what the server is told. */
private const val UPDATE_EVERY_MS = 1000L

/** What a film of the server that neither plays nor converts says. */
private const val CANNOT_PLAY = "This film cannot be played: neither its file nor the server's conversion of it plays on this phone."

/** What a title of the server says when the server cannot be reached: it may well play once it answers. */
const val UNREACHABLE = "The server cannot be reached. Check the phone's connection, then try again."

/** What a title of the server says when the phone does not trust its certificate. */
const val UNTRUSTED = "The phone does not trust this server's certificate. Check the network the phone is on, then try again."

/** What a film whose decoder stalled, the phone's and then the software one, says (#268). */
const val STOPPED = "This film stopped playing."

/** How often the player looks whether the film stalled ([Playback.watch]). */
private const val WATCH_EVERY_MS = 1000L

/** What a download that does not play says: it is never converted. */
private const val CANNOT_PLAY_DOWNLOAD = "This download cannot be played."

/** The last report of a film left goes from here: the screen is gone by the time it is sent. */
private val leaving = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** What the player plays: a file picked on the phone, or a film of the server. */
sealed interface PlayerSource {
    data class File(val uri: Uri) : PlayerSource

    /** [playback] from [start] seconds; [onNext] plays the next episode. */
    class Server(
        val playback: ServerPlayback,
        val start: Double,
        val onNext: (NextEpisode) -> Unit,
        /** Removes the download playing, for one that does not play. */
        val onRemove: (() -> Unit)? = null,
        /** What mpv checks an https server's certificate against ([Authorities.forStream]). */
        val authorities: java.io.File? = null,
        /** Opens the title again, once the server could not be reached. */
        val onRetry: (() -> Unit)? = null,
        /** The server no longer accepts the token. */
        val onSignedOut: () -> Unit = {},
        /** Played through a playlist: its end offers [after], the title after it, and nothing after the last. */
        val inPlaylist: Boolean = false,
        val after: NextEpisode? = null,
        /** The mark already showed while the server was asked: the opening shows it at once. */
        val markAtOnce: Boolean = false,
    ) : PlayerSource
}

/** The controls keep clear of the camera's cutout and the gesture bar, wherever the phone turns. */
private val safe: WindowInsets
    @Composable get() = WindowInsets.safeDrawing.union(WindowInsets.mandatorySystemGestures)

/** A picked film, full screen, immersive, the screen kept on. Back closes it. */
@Composable
fun PlayerScreen(film: Uri, onClose: () -> Unit) = PlayerScreen(PlayerSource.File(film), onClose)

/** A film, full screen, immersive, the screen kept on. Back closes it. */
@Composable
fun PlayerScreen(source: PlayerSource, onClose: () -> Unit) {
    // The player's words keep Material's line height: the pages' tighter one is not theirs (#282).
    ProvideTextStyle(LocalTextStyle.current.copy(lineHeight = PLAYER_LINE_HEIGHT)) { Player(source, onClose) }
}

/** Material's line height, which the player's words were set with. */
private val PLAYER_LINE_HEIGHT = 24.sp

@Composable
private fun Player(source: PlayerSource, onClose: () -> Unit) {
    val context = LocalContext.current
    val newPlayer = { hwdec: String ->
        val fonts = File(context.filesDir, "fonts.conf")
        fonts.writeText(MpvOptions.fontsConf(File(context.cacheDir, "fontconfig").path))
        val served = source as? PlayerSource.Server
        LibMpv(context.applicationContext, fonts, served?.playback?.stream()?.header, served?.authorities, hwdec)
    }
    // Replaced in place when its decoder stalls (#268): the film goes on with another mpv and surface.
    var inUse by remember { mutableStateOf(newPlayer(MpvOptions.HWDEC)) }
    val player = inUse
    // Where the film opens again on a new player; none for the first.
    var reopenAt by remember { mutableStateOf<Double?>(null) }
    val playback = remember {
        val prefs = SharedPlayerPrefs(context.getSharedPreferences(SharedPlayerPrefs.NAME, Context.MODE_PRIVATE))
        Playback(player, ContentDocuments(context.contentResolver), prefs)
    }
    val server = remember { (source as? PlayerSource.Server)?.let { ServerPlay(playback, it.playback) } }
    // What the screen shows of the film comes from its source.
    val title = remember {
        when (source) {
            is PlayerSource.File ->
                runCatching { ContentDocuments(context.contentResolver).name(source.uri) }.getOrNull()
                    ?: source.uri.lastPathSegment.orEmpty()
            is PlayerSource.Server -> source.playback.heading
        }
    }
    var line by remember { mutableStateOf((source as? PlayerSource.Server)?.playback?.line()) }
    // The quality checked in the settings; a change shows the turning mark over the last picture
    // until the new stream draws one.
    val qualities = remember { (source as? PlayerSource.Server)?.playback?.qualities().orEmpty() }
    var quality by remember { mutableStateOf((source as? PlayerSource.Server)?.playback?.quality()) }
    var changing by remember { mutableStateOf(false) }
    val thumbs = remember { (source as? PlayerSource.Server)?.let { Thumbs(it.playback) } }
    var failure by remember { mutableStateOf<String?>(null) }

    // The server is told where the viewer stopped once, whichever way they leave.
    var left by remember { mutableStateOf(false) }
    val leave = {
        val last = server?.leave()
        if (server != null && last != null) {
            left = true
            val app = context.applicationContext
            leaving.launch {
                server.finish(last)
                // A download's play may be in the journal now: the sync tells it once a network is there.
                if (server.server.downloaded) Syncing.start(app)
            }
        }
    }
    val close = {
        leave()
        onClose()
    }

    val activity = context.findActivity()
    DisposableEffect(player) {
        player.observe(playback::onProperty, playback::onEvent)
        onDispose { player.destroy() }
    }
    DisposableEffect(Unit) {
        // A film is watched in landscape, either way up; the app follows the phone again after.
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val window = activity.window
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            leave()
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            // The phone's own brightness comes back.
            window.attributes = window.attributes.also { it.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    BackHandler(onBack = close)

    // The phone around the film (#235): calls, headphones, the lock screen, the small window.
    val mediaControls = remember { MediaControls(playback) }
    val media = remember { PlayerMedia(context.applicationContext, mediaControls) }
    val smallWindow = remember { SmallWindow(activity as ComponentActivity, media::smallWindowActions) { close() } }
    DisposableEffect(media) {
        smallWindow.start()
        onDispose {
            smallWindow.stop()
            media.release()
        }
    }
    val inSmallWindow = smallWindow.shown
    var poster by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(source) {
        val served = source as? PlayerSource.Server ?: return@LaunchedEffect
        poster = withContext(Dispatchers.IO) {
            runCatching { served.playback.poster() }.getOrNull()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        }
    }

    if (server != null) {
        LaunchedEffect(server) {
            launch { runCatching { withContext(Dispatchers.IO) { server.loadMarked() } } }
            while (!left) {
                delay(UPDATE_EVERY_MS)
                val tick = playback.tick()
                when (val step = withContext(Dispatchers.IO) { server.update(tick) }) {
                    PlayStep.CannotPlay -> {
                        failure = if (source is PlayerSource.Server && source.playback.downloaded) CANNOT_PLAY_DOWNLOAD else CANNOT_PLAY
                        return@LaunchedEffect
                    }
                    PlayStep.Unreachable -> {
                        failure = UNREACHABLE
                        return@LaunchedEffect
                    }
                    PlayStep.SignedOut -> {
                        (source as? PlayerSource.Server)?.onSignedOut?.invoke()
                        return@LaunchedEffect
                    }
                    else -> {
                        server.apply(step)
                        if (step is PlayStep.Reload && source is PlayerSource.Server) line = source.playback.line()
                        // A quality the core answered: the one checked is the one it plays now, a refused
                        // one leaving it as it was. The turning mark stays while a new stream loads or
                        // another choice waits.
                        if (server.answeredChoice && source is PlayerSource.Server) {
                            quality = source.playback.quality()
                            changing = step is PlayStep.Reload || server.choosing
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(thumbs) { thumbs?.load() }

    // mpv did not let go of the surface in time (#260): the server is told where the film stopped, and it closes.
    var givenUp by remember { mutableStateOf(false) }
    LaunchedEffect(givenUp) { if (givenUp) close() }
    // A decoder that stalls (#268): the film goes on where it was with the software decoder, once,
    // with no word to the viewer; if that stalls too, it stopped playing. Try again starts over.
    val goOn = { software: Boolean ->
        val at = playback.state.value.position
        player.abandon()
        val next = newPlayer(if (software) "no" else MpvOptions.HWDEC)
        playback.use(next, software)
        reopenAt = at
        inUse = next
    }
    LaunchedEffect(player) {
        while (true) {
            delay(WATCH_EVERY_MS)
            if (failure != null) continue
            when (playback.watch()) {
                is Watch.Software -> {
                    goOn(true)
                    break
                }
                Watch.Stopped -> {
                    player.abandon()
                    failure = STOPPED
                    break
                }
                Watch.Plays -> {}
            }
        }
    }
    val surface = remember(player) {
        object : SurfaceHolder.Callback {
            private var opened = false

            override fun surfaceCreated(holder: SurfaceHolder) {
                player.attach(holder.surface)
                if (opened) return
                opened = true
                try {
                    val at = reopenAt
                    when {
                        source is PlayerSource.File -> playback.open(source.uri, at ?: 0.0)
                        source is PlayerSource.Server && at != null -> server?.reopen(at)
                        source is PlayerSource.Server -> server?.start(source.start)
                    }
                } catch (e: Exception) {
                    failure = "This file cannot be opened."
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                playback.resize(width, height)

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                player.setProperty("pause", "yes")
                // A player replaced for a stalled one lets go of nothing: the film goes on.
                if (!player.detach() && player === inUse) givenUp = true
            }
        }
    }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                playback.addSubtitle(uri)
            } catch (e: Exception) {
                Toast.makeText(context, "This file cannot be opened", Toast.LENGTH_LONG).show()
            }
        }
    }

    val state by playback.state.collectAsState()
    // A picked file that ends before it loads does not play; the core decides for the server's.
    LaunchedEffect(state.failed) {
        if (state.failed && source is PlayerSource.File) failure = "This file cannot be played."
    }
    // Playing takes the audio focus; a film the viewer plays again is theirs, not a call's.
    LaunchedEffect(state.paused) {
        mediaControls.onPaused(state.paused)
        if (!state.paused) media.takeFocus()
    }
    LaunchedEffect(state.paused, state.ended, state.duration, state.speed, state.seeks, line, poster) {
        delay(SESSION_SETTLES_MS)
        media.show(nowPlaying(title, line, playback.state.value), poster)
    }
    LaunchedEffect(state.loaded, state.paused, state.ended, state.width, state.height, failure) {
        smallWindow.update(keepsInSmallWindow(state, failure != null), state.width, state.height)
    }
    // A marked intro skipped by itself when the settings say so, as its button skips it.
    LaunchedEffect(state.position) { server?.skipByItself(state.position) }

    var controls by remember { mutableStateOf(true) }
    var stats by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(Panel.None) }
    var touches by remember { mutableIntStateOf(0) }
    var scrub by remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(controls, touches, state.paused, panel, scrub) {
        if (controls && !state.paused && panel == Panel.None && scrub == null) {
            delay(CONTROLS_SHOWN_MS)
            controls = false
        }
    }
    // The small window shows the picture and its subtitles alone.
    LaunchedEffect(inSmallWindow) {
        if (inSmallWindow) {
            controls = false
            panel = Panel.None
            scrub = null
        }
    }
    // Back closes an open panel before the player.
    BackHandler(enabled = panel != Panel.None) { panel = Panel.None }

    // A double tap's mark on its side, and the brightness or volume gauge.
    var skipped by remember { mutableIntStateOf(0) }
    var skippedForward by remember { mutableStateOf(true) }
    var skipShown by remember { mutableStateOf(false) }
    LaunchedEffect(skipped) {
        if (skipped > 0) {
            skipShown = true
            delay(500)
            skipShown = false
        }
    }
    var gaugeMoved by remember { mutableIntStateOf(0) }
    var gaugeShown by remember { mutableStateOf(false) }
    var gaugeBrightness by remember { mutableStateOf(true) }
    var gaugeLevel by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(gaugeMoved) {
        if (gaugeMoved > 0) {
            gaugeShown = true
            delay(900)
            gaugeShown = false
        }
    }
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    var brightness by remember { mutableFloatStateOf(-1f) }
    var volume by remember { mutableFloatStateOf(-1f) }
    val slide: (Boolean, Float) -> Unit = { leftHalf, by ->
        if (leftHalf) {
            if (brightness < 0) {
                brightness = activity.window.attributes.screenBrightness.takeIf { it >= 0 }
                    ?: (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
            }
            brightness = (brightness + by).coerceIn(0.01f, 1f)
            activity.window.attributes = activity.window.attributes.also { it.screenBrightness = brightness }
            gaugeLevel = brightness
        } else {
            val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            if (volume < 0) volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / most
            volume = (volume + by).coerceIn(0f, 1f)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (volume * most).roundToInt(), 0)
            gaugeLevel = volume
        }
        gaugeBrightness = leftHalf
        gaugeMoved++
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
        // mpv's surface is made once the screen lies down, at that size: made upright and resized as
        // the phone turns, mpv went on drawing into a buffer of the upright size, stretched by the
        // system (#253). A split screen ignores the orientation asked: the surface is made at once
        // there. A phone that never turns gets it after a few seconds.
        val lyingDown = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        var surfaceMade by remember { mutableStateOf(false) }
        LaunchedEffect(lyingDown) {
            if (!lyingDown && !activity.isInMultiWindowMode) delay(TURN_WAIT_MS)
            surfaceMade = true
        }
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout).onSizeChanged { pictureHeight = it.height }) {
            if (surfaceMade) {
                // A new player gets a new surface: the one given up keeps the old one.
                key(player) {
                    AndroidView(
                        factory = { SurfaceView(it).apply { holder.addCallback(surface) } },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            controls = !controls
                            touches++
                        },
                        onDoubleTap = { at ->
                            val forward = at.x > size.width / 2
                            playback.skipBy(if (forward) SKIP_SECONDS else -SKIP_SECONDS)
                            skippedForward = forward
                            skipped++
                            touches++
                        },
                    )
                }
                // After the taps: it sees each move first, and a drag or a pinch it takes is no tap.
                .pointerInput(Unit) {
                    pictureGestures(
                        onZoom = { playback.zoomBy(it) },
                        onSlide = slide,
                        onSlideEnd = { volume = -1f },
                    )
                },
        )
        // Until the first picture is drawn at the surface's size, the title over black: nothing mpv
        // draws before it (a picture drawn upright, stretched while the phone turns, #253) is seen.
        // `playback-restart` says mpv plays; a picture that came without it still shows after a few
        // seconds. Once the film showed, a change of the surface's size shows black, not a stretched
        // picture, until mpv draws at the new size.
        val ready = eachStream(
            state,
            onLoaded = {
                if (server != null && source is PlayerSource.Server) runCatching { withContext(Dispatchers.IO) { playback.addServerSubtitles() } }
            },
            onReady = { if (server?.choosing != true) changing = false },
        )
        // A size mpv never reports as the surface's (a phone of its own, a return while paused)
        // never hides the film for good.
        var sizeWaited by remember { mutableStateOf(false) }
        LaunchedEffect(ready, state.drawnAtSurfaceSize) {
            sizeWaited = false
            if (ready && !state.drawnAtSurfaceSize) {
                delay(FIRST_PICTURE_WAIT_MS)
                sizeWaited = true
            }
        }
        var revealed by remember { mutableStateOf(false) }
        // A change of quality keeps the last picture, the turning mark over it.
        val hidden = if (changing) Cover.None else cover(ready, state.drawnAtSurfaceSize, revealed, sizeWaited)
        LaunchedEffect(hidden) { if (hidden == Cover.None) revealed = true }
        SkipMark(skipShown, skippedForward)
        // The film waiting for the network (#345): never with another mark on the screen.
        val opening = hidden != Cover.None
        val waiting = rememberNetworkWait(state.buffering, state.cacheFilling, allowed = !opening && !changing && failure == null)
        val inButton = controls && !inSmallWindow
        if (waiting != null) NetworkWaitMark(waiting, inButton = inButton, small = inSmallWindow)
        if (!inSmallWindow) AnimatedVisibility(controls, enter = fadeIn(CONTROLS_IN), exit = fadeOut(CONTROLS_OUT)) {
            Controls(
                title = title,
                line = line,
                state = state,
                waiting = waiting?.pose,
                playback = playback,
                marks = server?.marked.orEmpty().map { it.start to it.end },
                thumbs = thumbs,
                panel = panel,
                onPanel = {
                    panel = it
                    touches++
                },
                scrub = scrub,
                onScrub = {
                    scrub = it
                    touches++
                },
                onClose = close,
                onTouch = { touches++ },
                onHeight = { controlsHeight = it },
            )
        }
        // Over the controls while they show, low over the picture when they hide.
        val lift by animateFloatAsState(if (controls) controlsHeight.toFloat() else 0f, if (controls) CONTROLS_IN else CONTROLS_OUT, label = "offers")
        val offers = Modifier.align(Alignment.BottomEnd).layout { measurable, constraints ->
            val placed = measurable.measure(constraints)
            layout(placed.width, placed.height) { placed.place(0, -lift.roundToInt()) }
        }
        // Not while the seek bar is dragged: the thumbnail above the finger shows there.
        val skip = if (scrub == null && !inSmallWindow) server?.skip(state.position) else null
        if (skip != null) {
            Offer(skip.label, offers) { server?.skipNow() }
        }
        if (server != null && source is PlayerSource.Server) {
            val upNext = remember { UpNext(SystemClock::uptimeMillis) }
            var next by remember { mutableStateOf<NextEpisode?>(null) }
            var left by remember { mutableStateOf<Int?>(null) }
            val play = { episode: NextEpisode ->
                leave()
                source.onNext(episode)
            }
            // At the end, the next episode: counted down when the settings say so, in the small
            // window too, where nothing is drawn; else it waits for a tap. Gone again once the film
            // plays on: a seek back from the end.
            LaunchedEffect(state.ended) {
                upNext.cancel()
                next = null
                left = null
                if (!state.ended) return@LaunchedEffect
                // In a playlist, the title after it, and nothing after the last.
                val found = offeredAtTheEnd(source.inPlaylist, source.after) { runCatching { withContext(Dispatchers.IO) { server.nextAtTheEnd() } }.getOrNull() }
                    ?: return@LaunchedEffect
                upNext.offer(found, server.nextByItself)
                next = found
                while (upNext.episode != null) {
                    left = upNext.secondsLeft() ?: break
                    upNext.take()?.let { play(it) }
                    delay(250)
                }
            }
            // Back stays on this film while the next one is counted down.
            BackHandler(enabled = next != null && left != null) {
                upNext.cancel()
                next = null
                left = null
            }
            next?.takeUnless { inSmallWindow }?.let { episode ->
                val counted = left
                // Full, it empties over the count, still while another mark moves or the phone's animations are off.
                val still = waiting != null || !StartLogo.animations()
                val clock = reelClock(counted != null && !still)
                Offer(
                    if (counted == null) "Next: ${episode.label}" else "Next: ${episode.label} in $counted",
                    offers,
                    mark = counted?.let { { clock.floatValue.let { countdownPose(upNext.share() ?: 0f, still) } } },
                    onDismiss = counted?.let {
                        {
                            upNext.cancel()
                            next = null
                            left = null
                        }
                    },
                ) { upNext.take(asked = true)?.let { play(it) } }
            }
        }
        if (stats && !inSmallWindow) {
            Stats(state, Modifier.align(Alignment.CenterStart).windowInsetsPadding(safe).padding(16.dp))
        }
        AnimatedVisibility(
            gaugeShown,
            modifier = Modifier.align(if (gaugeBrightness) Alignment.CenterStart else Alignment.CenterEnd),
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(300)),
        ) {
            Gauge(if (gaugeBrightness) Icons.Brightness else Icons.Volume, gaugeLevel, Modifier.windowInsetsPadding(safe).padding(horizontal = 40.dp))
        }

        // Panels: a touch beside one closes it.
        if (panel != Panel.None) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { panel = Panel.None } })
        }
        AnimatedVisibility(
            panel == Panel.Tracks && !inSmallWindow,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally(tween(220)) { it / 3 } + fadeIn(tween(220)),
            exit = slideOutHorizontally(tween(180)) { it / 3 } + fadeOut(tween(180)),
        ) {
            TracksPanel(
                state = state,
                playback = playback,
                onAddSubtitle = {
                    panel = Panel.None
                    subtitlePicker.launch(arrayOf("*/*"))
                },
                // Under the top bar, its buttons left free.
                modifier = Modifier.windowInsetsPadding(safe).padding(start = 12.dp, end = 12.dp, top = 72.dp, bottom = 12.dp),
            )
        }
        AnimatedVisibility(
            panel == Panel.Settings && !inSmallWindow,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(240)) { it } + fadeIn(tween(240)),
            exit = slideOutVertically(tween(200)) { it } + fadeOut(tween(200)),
        ) {
            SettingsSheet(
                state = state,
                playback = playback,
                stats = stats,
                onStats = { stats = !stats },
                qualities = qualities,
                quality = quality,
                onQuality = { chosen ->
                    if (server != null && chosen != quality) {
                        server.choose(chosen)
                        changing = true
                        panel = Panel.None
                    }
                },
            )
        }

        AnimatedVisibility(hidden == Cover.Black && failure == null, enter = fadeIn(tween(0)), exit = fadeOut(tween(150))) {
            Box(Modifier.fillMaxSize().background(Color.Black))
        }
        // Each opening of a stream (the first, and the film going on with another mpv) has its own steps.
        var openings by remember { mutableIntStateOf(0) }
        LaunchedEffect(hidden == Cover.Opening) { if (hidden == Cover.Opening) openings++ }
        if (failure == null) {
            key(openings) {
                OpeningCover(
                    opened = hidden != Cover.Opening,
                    // The server gave the playback before this screen opened: the first step is done.
                    steps = if (state.loaded) 2 else 1,
                    title = title,
                    onBack = close,
                    small = inSmallWindow,
                    markAtOnce = (source as? PlayerSource.Server)?.markAtOnce == true,
                )
            }
        }
        if (changing && failure == null) QualityMark()
        AnimatedVisibility(failure != null, enter = fadeIn(tween(250)), exit = fadeOut(tween(0))) {
            val remove = (source as? PlayerSource.Server)?.onRemove?.takeIf { failure == CANNOT_PLAY_DOWNLOAD }
            val retry = (source as? PlayerSource.Server)?.onRetry?.takeIf { failure == UNREACHABLE }
            val tryAgain: (() -> Unit)? = when {
                // The film left is told to the server, which the next try resumes from.
                retry != null -> { { leave(); retry() } }
                // A film that stopped playing starts over in place, with the phone's decoder.
                failure == STOPPED -> { { failure = null; goOn(false) } }
                else -> null
            }
            PlayerError(
                failure.orEmpty(),
                onBack = close,
                onRemove = remove?.let { { it(); close() } },
                onRetry = tryAgain,
            )
        }
    }
}

/**
 * What the screen does once for each stream mpv plays: [onLoaded] once it is loaded (the server's
 * subtitle files are added to it), [onReady] once it is ready. Ready is its first picture drawn: mpv
 * said it plays (`playback-restart`), or a picture that came without it has shown for a few seconds.
 * Each effect follows the count of streams opened too: a stream that loads and plays between two
 * frames is never seen not loaded nor not ready (#280).
 */
@Composable
fun eachStream(state: PlayerState, onLoaded: suspend () -> Unit, onReady: () -> Unit): Boolean {
    // The wait of the stream before does not count for this one.
    var waited by remember(state.opened) { mutableStateOf(false) }
    LaunchedEffect(state.opened, state.picture) {
        waited = false
        if (state.picture) {
            delay(FIRST_PICTURE_WAIT_MS)
            waited = true
        }
    }
    val ready = state.picture && (state.restarted || waited)
    LaunchedEffect(state.opened, state.loaded) {
        if (state.loaded) onLoaded()
    }
    LaunchedEffect(state.opened, ready) {
        if (ready) onReady()
    }
    return ready
}

/**
 * Over black while a film opens: the mark ([pose], once [markShown]), the title under it, and a way
 * back; in the [small] window the mark alone, as big as fits. A screen reader hears "Loading" and
 * the title once; the mark is silent. [ending]: the circle opens ([OpeningCover]), which draws the
 * black and the mark itself; the title fades, and a touch reaches the picture. [onMark]: where the
 * mark's middle is in the window, and its half size, in pixels.
 */
@Composable
internal fun PlayerLoading(
    title: String?,
    onBack: () -> Unit,
    pose: () -> ReelPose = { ReelPose() },
    markShown: Boolean = true,
    small: Boolean = false,
    ending: (() -> OpeningEnd)? = null,
    onMark: (Offset, Float) -> Unit = { _, _ -> },
) {
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .then(
                if (ending != null) Modifier
                // What is under it waits: a touch here reaches nothing.
                else Modifier.background(Color.Black).pointerInput(Unit) { detectTapGestures {} },
            )
            .testTag("player-loading"),
    ) {
        val size = markSize(small, maxWidth, maxHeight)
        if (!small && ending == null) {
            RoundIcon(Icons.Back, "Back", Modifier.align(Alignment.TopStart).windowInsetsPadding(safe).padding(12.dp), onClick = onBack)
        }
        Column(
            Modifier.align(Alignment.Center).padding(horizontal = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // What a screen reader hears, once; the mark in it says nothing, and its tag stays for the tests.
            Box(
                Modifier
                    .size(size)
                    .onGloballyPositioned {
                        val bounds = it.boundsInRoot()
                        onMark(bounds.center, bounds.width / 2)
                    }
                    .semantics {
                        contentDescription = listOfNotNull("Loading", title?.takeIf { !small && it.isNotEmpty() }).joinToString(", ")
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                // Drawn by the circle while it opens.
                if (markShown && ending == null) Reel(pose, size, Modifier.testTag("opening-mark"))
            }
            if (markShown && !small && !title.isNullOrEmpty()) {
                Text(
                    title,
                    // Said with "Loading" above.
                    Modifier.graphicsLayer { alpha = ending?.invoke()?.words ?: 1f }.clearAndSetSemantics {},
                    color = Cream,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A film that does not play: why, and the way back; a download, the way to remove it too. */
@Composable
fun PlayerError(why: String, onBack: () -> Unit, onRemove: (() -> Unit)? = null, onRetry: (() -> Unit)? = null) {
    Box(
        Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTapGestures {} },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .windowInsetsPadding(safe)
                .padding(24.dp)
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(PanelGround)
                .border(1.dp, Line, RoundedCornerShape(16.dp))
                .padding(24.dp)
                .testTag("player-error"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // The server lost: the ball falls and swings, still at last; not for the other errors.
            if (why == UNREACHABLE) LostMark()
            Text(why, color = Cream, fontSize = 16.sp, textAlign = TextAlign.Center)
            // The way out of the error first, filled; Back beside it, the quiet one. Alone, Back is the main action.
            val main = onRetry?.let { Triple("Try again", "error-retry", it) } ?: onRemove?.let { Triple("Remove", "error-remove", it) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (main != null) ErrorAction(main.first, main.second, filled = true, onClick = main.third)
                ErrorAction("Back", "error-back", filled = main == null, onClick = onBack)
            }
        }
    }
}

/** A button of [PlayerError]: Cream when [filled], else outlined. */
@Composable
private fun ErrorAction(label: String, tag: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(48.dp)
            .clip(CircleShape)
            .then(if (filled) Modifier.background(Cream) else Modifier.border(1.dp, Line, CircleShape))
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (filled) Ink else Cream,
            fontSize = 15.sp,
            fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun Controls(
    title: String,
    line: String?,
    state: PlayerState,
    /** The film waits for the network: the middle button carries the mark. */
    waiting: (() -> ReelPose)?,
    playback: Playback,
    marks: List<Pair<Double, Double>>,
    thumbs: Thumbs?,
    panel: Panel,
    onPanel: (Panel) -> Unit,
    scrub: Double?,
    onScrub: (Double?) -> Unit,
    onClose: () -> Unit,
    onTouch: () -> Unit,
    onHeight: (Int) -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        // The darkening behind the controls, so they read over a bright picture.
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(140.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent))),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(220.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f)))),
        )

        Row(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsPadding(safe)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon(Icons.Back, "Back", Modifier.testTag("player-back"), onClick = onClose)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(title, color = Cream, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!line.isNullOrEmpty()) {
                    Text(line, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            RoundIcon(Icons.Subtitles, "Audio and subtitles", Modifier.testTag("tracks"), selected = panel == Panel.Tracks) {
                onPanel(if (panel == Panel.Tracks) Panel.None else Panel.Tracks)
            }
            Spacer(Modifier.width(8.dp))
            RoundIcon(Icons.Settings, "Settings", Modifier.testTag("settings"), selected = panel == Panel.Settings) {
                onPanel(if (panel == Panel.Settings) Panel.None else Panel.Settings)
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .testTag("bottom-controls")
                .fillMaxWidth()
                // Before the padding below: the whole bar, insets included.
                .onSizeChanged { onHeight(it.height) }
                .windowInsetsPadding(safe)
                .padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
        ) {
            val position = scrub ?: state.position
            SeekBar(
                position = position,
                duration = state.duration,
                marks = marks,
                thumbs = thumbs,
                scrubbing = scrub != null,
                onScrub = onScrub,
                onSeek = {
                    playback.seek(it)
                    onScrub(null)
                },
            )
            // As on the desktop, the buttons sit under the bar, never in the middle of the picture:
            // the subtitles rise above everything the controls cover, so none is ever under one.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Text(clock(position), Modifier.testTag("elapsed"), color = Cream, fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkipButton("−10", "Back 10 seconds") {
                        onTouch()
                        playback.skipBy(-SKIP_SECONDS)
                    }
                    PlayPause(state.paused, waiting) {
                        onTouch()
                        playback.togglePause()
                    }
                    SkipButton("+10", "Forward 10 seconds") {
                        onTouch()
                        playback.skipBy(SKIP_SECONDS)
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    timeLeft(position, state.duration, state.speed, LocalTime.now())?.let {
                        Text(it, color = Muted, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * The desktop's thin bar and its round knob, on a strip taller than the bar so a thumb finds it.
 * While it is dragged, the thumbnail of that moment shows above the finger, with its time.
 */
@Composable
private fun SeekBar(
    position: Double,
    duration: Double,
    marks: List<Pair<Double, Double>>,
    thumbs: Thumbs?,
    scrubbing: Boolean,
    onScrub: (Double?) -> Unit,
    onSeek: (Double) -> Unit,
) {
    val played = if (duration > 0) (position / duration).coerceIn(0.0, 1.0).toFloat() else 0f
    var width by remember { mutableIntStateOf(0) }
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    val cut = thumbs?.layout
    val cell = if (scrubbing && cut != null) cut.cellAt(position) else null
    LaunchedEffect(cell?.tile) { cell?.tile?.let { thumbs?.fetchAround(it) } }

    Box(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .onSizeChanged { width = it.width }
            .testTag("seek-bar")
            .semantics { contentDescription = "Seek" }
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun at(x: Float) = (x / size.width).coerceIn(0f, 1f) * duration
                    try {
                        onScrub(at(down.position.x))
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                onSeek(at(change.position.x))
                                break
                            }
                            onScrub(at(change.position.x))
                            change.consume()
                        }
                    } finally {
                        onScrub(null)
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val bar = 4.dp.toPx()
            val top = size.height / 2 - bar / 2
            val radius = CornerRadius(bar / 2)
            drawRoundRect(Color.White.copy(alpha = 0.25f), Offset(0f, top), Size(size.width, bar), radius)
            if (duration > 0) {
                for ((start, end) in marks) {
                    val from = (start / duration).coerceIn(0.0, 1.0).toFloat() * size.width
                    val to = (end / duration).coerceIn(0.0, 1.0).toFloat() * size.width
                    drawRect(Color.White.copy(alpha = 0.45f), Offset(from, top), Size(to - from, bar))
                }
            }
            drawRoundRect(Cream, Offset(0f, top), Size(played * size.width, bar), radius)
            drawCircle(Cream, radius = (if (scrubbing) 10 else 7).dp.toPx(), center = Offset(played * size.width, size.height / 2))
        }
        if (scrubbing) {
            // Above the bar, centred on the finger and kept inside the screen; it takes no room.
            Box(
                Modifier
                    .testTag("seek-preview")
                    .layout { measurable, _ ->
                        val preview = measurable.measure(Constraints())
                        layout(0, 0) {
                            val x = (played * width - preview.width / 2f).roundToInt().coerceIn(0, (width - preview.width).coerceAtLeast(0))
                            preview.place(x, -preview.height - gap + 6)
                        }
                    },
            ) { Preview(clock(position), cut, cell, thumbs) }
        }
    }
}

@Composable
private fun Preview(time: String, cut: Thumbnails?, cell: org.bobine.core.Cell?, thumbs: Thumbs?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (cut != null && cell != null && cut.width > 0) {
            val shape = RoundedCornerShape(8.dp)
            Box(
                Modifier
                    .size(width = 176.dp, height = (176f * cut.height / cut.width).dp)
                    .clip(shape)
                    .background(PanelGround)
                    .border(1.dp, Line, shape),
            ) {
                val tile = thumbs?.tile(cell.tile)
                val left = cell.column * cut.width
                val top = cell.row * cut.height
                if (tile != null && tile.width >= left + cut.width && tile.height >= top + cut.height) {
                    Canvas(Modifier.fillMaxSize().testTag("thumbnail")) {
                        drawImage(
                            tile,
                            srcOffset = IntOffset(left, top),
                            srcSize = IntSize(cut.width, cut.height),
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                        )
                    }
                }
            }
        }
        Text(
            time,
            Modifier.clip(CircleShape).background(PanelGround).padding(horizontal = 10.dp, vertical = 4.dp),
            color = Cream,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** The audio tracks, the subtitle tracks (Off first) and the subtitles' size, at the right. */
@Composable
private fun TracksPanel(state: PlayerState, playback: Playback, onAddSubtitle: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .width(340.dp)
            .fillMaxHeight()
            .clip(shape)
            .background(PanelGround)
            .border(1.dp, Line, shape)
            .pointerInput(Unit) { detectTapGestures {} }
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp)
            .testTag("tracks-panel"),
    ) {
        SectionTitle("Audio")
        if (state.audioTracks.isEmpty()) {
            Text("No audio track", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = Muted, fontSize = 15.sp)
        }
        state.audioTracks.forEach { track ->
            ChoiceLine(track.label, track.selected) { playback.selectAudio(track.id) }
        }
        SectionTitle("Subtitles")
        ChoiceLine("Off", state.subtitleTracks.none { it.selected }) { playback.selectSubtitle(null) }
        state.subtitleTracks.forEach { track ->
            ChoiceLine(track.label, track.selected) { playback.selectSubtitle(track.id) }
        }
        ChoiceLine("Add a subtitle file", selected = false, mark = false, onClick = onAddSubtitle)
        SectionTitle("Subtitle size")
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextRound("A−", "Smaller subtitles") { playback.changeSubtitleSize(-1) }
            Text(
                MpvOptions.number(state.subtitleScale).dropLast(2) + "×",
                Modifier.weight(1f),
                color = Cream,
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
            )
            TextRound("A+", "Larger subtitles") { playback.changeSubtitleSize(1) }
        }
    }
}

/**
 * The picture's fit, the speed, the quality of a film of the server ([qualities] under Original,
 * none for a download), and the statistics as the last line, from the bottom.
 */
@Composable
private fun SettingsSheet(
    state: PlayerState,
    playback: Playback,
    stats: Boolean,
    onStats: () -> Unit,
    qualities: List<Long> = emptyList(),
    quality: Long? = null,
    onQuality: (Long?) -> Unit = {},
) {
    val shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    Column(
        Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(PanelGround)
            .border(1.dp, Line, shape)
            .pointerInput(Unit) { detectTapGestures {} }
            .windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp)
            .testTag("settings-sheet"),
    ) {
        SectionTitle("Picture")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FitMode.entries.forEach { mode ->
                Chip(mode.label, state.fitMode == mode) { playback.setFitMode(mode) }
            }
        }
        SectionTitle("Speed")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SPEEDS.forEach { speed ->
                val label = (if (speed % 1.0 == 0.0) speed.toInt().toString() else speed.toString()) + "×"
                Chip(label, abs(state.speed - speed) < 0.001) { playback.setSpeed(speed) }
            }
        }
        if (qualities.isNotEmpty()) {
            SectionTitle("Quality")
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("qualities"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (listOf<Long?>(null) + qualities).forEach { offered ->
                    Chip(qualityLabel(offered), offered == quality) { onQuality(offered) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .height(52.dp)
                .toggleable(value = stats, onValueChange = { onStats() })
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Statistics", Modifier.weight(1f), color = Cream, fontSize = 15.sp)
            Switch(stats)
        }
    }
}

@Composable
private fun SectionTitle(label: String) {
    Text(
        label.uppercase(),
        Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
        color = Muted,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
    )
}

/** A line of a panel; [mark] leaves room for the tick of the one chosen. */
@Composable
private fun ChoiceLine(label: String, selected: Boolean, mark: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Line else Color.Transparent)
            .selectable(selected = selected, onClick = onClick)
            .height(48.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mark) {
            Box(Modifier.width(28.dp)) {
                if (selected) Icon(Icons.Check, contentDescription = null, tint = Cream, modifier = Modifier.size(18.dp))
            }
        }
        Text(label, color = if (mark) Cream else Muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(44.dp)
            .widthIn(min = 56.dp)
            .clip(CircleShape)
            .background(if (selected) Cream else Color.Transparent)
            .border(1.dp, if (selected) Cream else Line, CircleShape)
            .selectable(selected = selected, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (selected) Ink else Cream, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Switch(on: Boolean) {
    val knob by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "switch")
    Canvas(Modifier.size(width = 40.dp, height = 24.dp)) {
        val track = if (on) Cream else Color.White.copy(alpha = 0.25f)
        drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
        val radius = size.height / 2 - 3.dp.toPx()
        val x = size.height / 2 + knob * (size.width - size.height)
        drawCircle(if (on) Ink else Cream, radius, Offset(x, size.height / 2))
    }
}

/** A round button with one of the app's icons, 48 dp for a thumb. */
@Composable
private fun RoundIcon(icon: ImageVector, label: String, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (selected) Line else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Cream, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun TextRound(text: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .border(1.dp, Line, CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Cream, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun SkipButton(text: String, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f))
            .border(1.dp, Line, CircleShape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Cream, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
}

/**
 * Near white, round: pause while the film plays, play while it is paused. While the film waits for
 * the network it carries the mark ([waiting]) on a dark ground, and still pauses.
 */
@Composable
internal fun PlayPause(paused: Boolean, waiting: (() -> ReelPose)? = null, onClick: () -> Unit) {
    Box(
        Modifier
            .size(64.dp)
            .clip(CircleShape)
            .then(if (waiting != null) Modifier.background(PanelGround).border(1.dp, Line, CircleShape) else Modifier.background(Cream))
            .clickable(onClick = onClick)
            .testTag("play-pause")
            .semantics { contentDescription = if (paused) "Play" else "Pause" },
        contentAlignment = Alignment.Center,
    ) {
        if (waiting != null) {
            Reel(waiting, 40.dp, Modifier.testTag("play-pause-mark"))
        } else {
            Icon(if (paused) Icons.Play else Icons.Pause, contentDescription = null, tint = Ink, modifier = Modifier.size(30.dp))
        }
    }
}

/** A double tap's mark: the side it skipped, lit a moment, with what it skipped. */
@Composable
private fun SkipMark(shown: Boolean, forward: Boolean) {
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            shown,
            modifier = Modifier.align(if (forward) Alignment.CenterEnd else Alignment.CenterStart).fillMaxHeight().fillMaxWidth(0.3f),
            enter = fadeIn(tween(120)) + scaleIn(tween(160), initialScale = 0.9f),
            exit = fadeOut(tween(300)),
        ) {
            val glow = Color.White.copy(alpha = 0.14f)
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(if (forward) listOf(Color.Transparent, glow) else listOf(glow, Color.Transparent)),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (forward) "+10 s" else "−10 s", color = Cream, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The brightness or the volume while a drag changes it. */
@Composable
private fun Gauge(icon: ImageVector, level: Float, modifier: Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(PanelGround)
            .padding(horizontal = 12.dp, vertical = 14.dp)
            .testTag("gauge"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Cream, modifier = Modifier.size(20.dp))
        Box(Modifier.width(6.dp).height(120.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f))) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(level.coerceIn(0f, 1f)).background(Cream))
        }
    }
}

/**
 * The picture's own gestures: two fingers pinch to zoom; one dragged up or down changes the
 * brightness on the left half ([onSlide] `true`) or the volume on the right, by the share of the
 * height it moved. Taps are left to the tap detector: a drag or a pinch taken here is no tap.
 */
private suspend fun PointerInputScope.pictureGestures(
    onZoom: (Float) -> Unit,
    onSlide: (Boolean, Float) -> Unit,
    onSlideEnd: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val leftHalf = down.position.x < size.width / 2
        var sliding = false
        var pinching = false
        var lastY = down.position.y
        var lastSpan = 0f
        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size >= 2 && !sliding) {
                val span = (pressed[0].position - pressed[1].position).getDistance()
                if (pinching && lastSpan > 0f && span > 0f) onZoom(span / lastSpan)
                pinching = true
                lastSpan = span
                event.changes.forEach { it.consume() }
            } else if (!pinching && pressed.size == 1) {
                val change = pressed[0]
                if (!sliding) {
                    val dy = change.position.y - down.position.y
                    val dx = change.position.x - down.position.x
                    if (abs(dy) > viewConfiguration.touchSlop && abs(dy) > abs(dx) * 2) {
                        sliding = true
                        lastY = change.position.y
                    }
                }
                if (sliding) {
                    onSlide(leftHalf, (lastY - change.position.y) / size.height)
                    lastY = change.position.y
                    change.consume()
                }
            }
        }
        if (sliding) onSlideEnd()
    }
}

/**
 * A button over the picture, above the controls: Skip intro, the next episode; [onDismiss], a cross
 * beside it that refuses it.
 */
@Composable
internal fun Offer(label: String, modifier: Modifier, onDismiss: (() -> Unit)? = null, mark: (() -> ReelPose)? = null, onClick: () -> Unit) {
    Row(
        modifier.windowInsetsPadding(safe).padding(end = 24.dp, bottom = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .height(48.dp)
                .clip(CircleShape)
                .background(PanelGround)
                .border(1.dp, Line, CircleShape)
                .clickable(onClick = onClick)
                .padding(start = if (mark != null) 14.dp else 20.dp, end = 20.dp)
                .testTag("offer"),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mark != null) Reel(mark, OFFER_MARK, Modifier.testTag("offer-mark"))
                Text(label, color = Cream, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (onDismiss != null) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(PanelGround)
                    .border(1.dp, Line, CircleShape)
                    .clickable(onClick = onDismiss)
                    .testTag("offer-dismiss"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Clear, contentDescription = "Stay on this film", tint = Cream, modifier = Modifier.size(22.dp)) }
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
    Column(modifier.background(PanelGround, RoundedCornerShape(8.dp)).padding(12.dp, 8.dp).testTag("stats")) {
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
