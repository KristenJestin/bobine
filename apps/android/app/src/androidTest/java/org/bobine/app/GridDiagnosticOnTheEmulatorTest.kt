package org.bobine.app

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Test

/**
 * TEMPORARY (#226): how often the picture is drawn under a black grid, per scaler. Many players in
 * one run, each made as the app makes it (MpvOptions), over the 640x480 film, in Fit and in Fill
 * zoomed in; then side by side captures of a detailed 1080p and SD picture for each scaler.
 * Removed before the pull request is ready.
 */
class GridDiagnosticOnTheEmulatorTest : EmulatorTest() {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val dir by lazy { File(context.getExternalFilesDir(null), "screens").apply { mkdirs() } }

    private class Setting(val name: String, val options: List<Pair<String, String>>) {
        var players = 0
        var fitGrids = 0
        var zoomedGrids = 0
        var anyGrid = 0
        var failed = 0
        val hwdec = mutableMapOf<String, Int>()
    }

    private val today = Setting("lanczos", emptyList())
    private val bilinear = Setting("bilinear", listOf("scale" to "bilinear", "cscale" to "bilinear", "dscale" to "bilinear"))
    private val bicubic = Setting("bicubic_fast", listOf("scale" to "bicubic_fast", "cscale" to "bicubic_fast", "dscale" to "bicubic_fast"))

    @Test
    fun count_grids_per_scaler() {
        landscape()
        // Side by side first: a 1080p and an SD picture, in Fit and Fill, for each scaler.
        for ((round, setting) in listOf(today, bilinear, today, bicubic, today).withIndex()) {
            for (film in listOf(FILM_1080P, FILM_SD)) {
                play(film, setting) { mpv, _ ->
                    val name = "${film.substringBefore('.')}-${setting.name}-$round"
                    view(mpv, "Fit", 1f)
                    save(shot(), "sharp-$name-fit")
                    view(mpv, "Fill", 1f)
                    save(shot(), "sharp-$name-fill")
                    SystemClock.sleep(2_000)
                    save(shot(), "sharp-$name-fill-later")
                    view(mpv, "Fill", 2f)
                    save(shot(), "sharp-$name-fill-zoomed")
                }
            }
        }

        val started = SystemClock.uptimeMillis()
        val order = listOf(today, bilinear, today, bicubic)
        var n = 0
        while (SystemClock.uptimeMillis() - started < BUDGET_MS) {
            val setting = order[n % order.size]
            n++
            val ok = play(FILM_4X3, setting) { mpv, hwdec ->
                setting.players++
                setting.hwdec.merge(hwdec, 1, Int::plus)
                view(mpv, "Fit", 1f)
                val fit = shot()
                val fitLines = gridCount(fit)
                view(mpv, "Fill", 2f)
                val zoomed = shot()
                val zoomedLines = gridCount(zoomed)
                Log.i("grid", "player $n ${setting.name} hwdec=$hwdec fit=$fitLines zoomed=$zoomedLines")
                if (fitLines > 1) setting.fitGrids++
                if (zoomedLines > 1) setting.zoomedGrids++
                if (fitLines > 1 || zoomedLines > 1) {
                    setting.anyGrid++
                    save(fit, "grid-$n-${setting.name}-fit-$fitLines")
                    save(zoomed, "grid-$n-${setting.name}-zoomed-$zoomedLines")
                } else if (setting.players == 1) {
                    save(fit, "clean-${setting.name}-fit")
                    save(zoomed, "clean-${setting.name}-zoomed")
                }
            }
            if (!ok) setting.failed++
            report(n, SystemClock.uptimeMillis() - started)
        }
    }

    private fun report(n: Int, elapsedMs: Long) {
        val text = buildString {
            appendLine("players: $n in ${elapsedMs / 1000} s")
            for (s in listOf(today, bilinear, bicubic)) {
                appendLine(
                    "${s.name}: ${s.players} players, a grid in ${s.anyGrid} (Fit ${s.fitGrids}, Fill zoomed ${s.zoomedGrids}), " +
                        "${s.failed} did not play, hwdec ${s.hwdec}",
                )
            }
        }
        File(dir, "grid-diagnostic.txt").writeText(text)
        Log.i("grid", text)
    }

    private fun landscape() {
        rule.runOnUiThread {
            val activity = rule.activity
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.systemBars())
        }
        SystemClock.sleep(3_000)
    }

    /**
     * [film] played in a new player with [setting], made as the app makes it, on a new surface;
     * [body] runs once its first frame is shown, paused. False when it never played.
     */
    private fun play(film: String, setting: Setting, body: (LibMpv, String) -> Unit): Boolean {
        val file = File(context.cacheDir, film)
        if (!file.exists()) instrumentation.context.assets.open(film).use { from -> file.outputStream().use { from.copyTo(it) } }
        val fonts = File(context.filesDir, "fonts.conf")
        fonts.writeText(MpvOptions.fontsConf(File(context.cacheDir, "fontconfig").path))
        val restarted = AtomicBoolean(false)
        var mpv: LibMpv? = null
        rule.runOnUiThread {
            val player = LibMpv(context.applicationContext, fonts)
            setting.options.forEach { (name, value) -> player.setProperty(name, value) }
            player.observe({ _, _ -> }, { if (it == MpvEvent.PLAYBACK_RESTART) restarted.set(true) })
            mpv = player
            rule.activity.setContent {
                AndroidView(
                    factory = { view ->
                        SurfaceView(view).apply {
                            holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    player.attach(holder.surface)
                                    player.setProperty("pause", "no")
                                    player.command("loadfile", file.path)
                                }

                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                                    player.resize(width, height)

                                override fun surfaceDestroyed(holder: SurfaceHolder) = player.detach()
                            })
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        val player = mpv!!
        try {
            // Compose's test clock moves only while the test waits for it: the SurfaceView is made then.
            rule.waitForIdle()
            val until = SystemClock.uptimeMillis() + 20_000
            while (!restarted.get() && SystemClock.uptimeMillis() < until) {
                rule.waitForIdle()
                SystemClock.sleep(50)
            }
            if (!restarted.get()) return false
            SystemClock.sleep(300)
            var hwdec = ""
            rule.runOnUiThread {
                player.setProperty("pause", "yes")
                hwdec = player.getString("hwdec-current").orEmpty()
            }
            body(player, hwdec)
            return true
        } finally {
            rule.runOnUiThread {
                rule.activity.setContent { }
                player.destroy()
            }
            rule.waitForIdle()
        }
    }

    private fun view(mpv: LibMpv, mode: String, zoom: Float) {
        rule.runOnUiThread {
            MpvOptions.view(FitMode.valueOf(mode), zoom).forEach { (name, value) -> mpv.setProperty(name, value) }
        }
        SystemClock.sleep(700)
    }

    private fun shot(): Bitmap = instrumentation.uiAutomation.takeScreenshot() ?: error("no screenshot")

    private fun save(shot: Bitmap, name: String) {
        File(dir, "diagnostic-$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /**
     * Lines of a grid: columns (rows) where, in at least 30 % of the rows (columns), a pixel near
     * black has lighter ground within 6 px on both sides. Lines 1 to 5 px thick; a clean picture,
     * its text and its controls give none.
     */
    private fun gridCount(shot: Bitmap): Int {
        val w = shot.width
        val h = shot.height
        val pixels = IntArray(w * h)
        shot.copy(Bitmap.Config.ARGB_8888, false).getPixels(pixels, 0, w, 0, 0, w, h)
        val luma = IntArray(w * h) { (Color.red(pixels[it]) * 3 + Color.green(pixels[it]) * 6 + Color.blue(pixels[it])) / 10 }
        fun line(x: Int, y: Int, dx: Int, dy: Int): Boolean {
            val c = luma[y * w + x]
            if (c > DARK) return false
            fun lighter(sign: Int) = (1..REACH).any { d -> luma[(y + sign * d * dy) * w + x + sign * d * dx] - c > STEP }
            return lighter(-1) && lighter(1)
        }
        var lines = 0
        for (x in INSET until w - INSET) {
            var hits = 0
            var samples = 0
            for (y in INSET until h - INSET step 2) {
                samples++
                if (line(x, y, 1, 0)) hits++
            }
            if (hits >= samples * SHARE) lines++
        }
        for (y in INSET until h - INSET) {
            var hits = 0
            var samples = 0
            for (x in INSET until w - INSET step 2) {
                samples++
                if (line(x, y, 0, 1)) hits++
            }
            if (hits >= samples * SHARE) lines++
        }
        return lines
    }

    private companion object {
        const val FILM_4X3 = "film-4x3-h264.mkv"
        const val FILM_1080P = "detail-1080p.mkv"
        const val FILM_SD = "detail-sd.mkv"
        const val BUDGET_MS = 0L
        const val DARK = 20
        const val STEP = 25
        const val REACH = 6
        const val SHARE = 0.3
        const val INSET = 40
    }
}
