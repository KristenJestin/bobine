package org.bobine.app

import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.log2

/** The largest pinch zoom, four times the picture. */
const val MAX_ZOOM = 4f

/** What the app sets on mpv, kept apart from the player so the tests can read it. */
object MpvOptions {
    /**
     * MediaCodec into the renderer without a copy (an AImageReader the GPU reads), so the
     * subtitles are still drawn by mpv over the hardware-decoded picture; where that fails, the
     * copy back to memory, still on the hardware decoder.
     */
    const val HWDEC = "mediacodec,mediacodec-copy"

    /**
     * Subtitles placed on the screen, not on the picture. When the picture is larger than the
     * screen (Fill, a zoom), the picture's edges are off screen; mpv tells libass that the screen
     * starts inside the picture, and with these options libass places the subtitles in the screen:
     * - `sub-use-margins`: plain text subtitles (SRT) placed in the screen, the picture's black bands
     *   included, never under the picture's off-screen edge.
     * - `sub-ass-force-margins`: the same for ASS dialogue. Lines an ASS file positions itself
     *   (signs, `\pos`) still follow the picture, as on the desktop.
     * - `blend-subtitles=no`: subtitles drawn at the screen's resolution over the picture, not
     *   blended into it, which would crop them with the picture.
     */
    val subtitlesOnScreen: List<Pair<String, String>> = listOf(
        "sub-use-margins" to "yes",
        "sub-ass-force-margins" to "yes",
        "blend-subtitles" to "no",
    )

    /**
     * Set once, before the player starts. [header] is the server's `Authorization`, which mpv sends
     * with every request of a film of the server: an option set before `init`, because mpv logs
     * the value of a property set after it (`Set property: …`), and so would log the token.
     *
     * Over https, mpv checks the server's certificate against [authorities], the phone's own
     * ([Authorities]): mpv checks none by default, and would send the token to whoever answers.
     *
     * mpv follows no redirect: FFmpeg sends [header] again to whatever host one names. The option
     * reaches every request FFmpeg makes, a conversion's segments included (mpv passes it on to
     * what the HLS demuxer opens); the core gives mpv the address the server's own redirects lead
     * to ([org.bobine.core.ServerPlayback.stream]).
     */
    fun initial(header: String? = null, authorities: File? = null): List<Pair<String, String>> = listOfNotNull(
        header?.let { "http-header-fields" to it },
        "tls-verify" to "yes",
        authorities?.let { "tls-ca-file" to it.path },
    ) + listOf(
        "stream-lavf-o" to "max_redirects=0",
    ) + listOf(
        // mpv's OpenGL renderer on the SurfaceView: it decodes, scales and draws the subtitles.
        "vo" to "gpu",
        "gpu-context" to "android",
        "hwdec" to HWDEC,
        // libass finds the phone's fonts through fontconfig (`fontsConf`).
        "sub-font-provider" to "fontconfig",
        // The last frame stays at the end, instead of a black screen.
        "keep-open" to "yes",
        // The app draws its own controls: no mpv messages over the picture.
        "osd-level" to "0",
    ) + scalers + subtitlesOnScreen

    /**
     * The picture scaled with weights the GPU computes, not read from a table: mpv's default
     * scalers (lanczos, hermite) upload their weights as a texture once per player, and on the
     * emulator that table sometimes came through with zeros, the whole film then drawn under a
     * black grid (#226). Bilinear was the sharper of the two scalers without a table on the
     * emulator's captures; a 1080p film in Fit on a 1080-line screen is not scaled at all.
     */
    val scalers: List<Pair<String, String>> = listOf(
        "scale" to "bilinear",
        "cscale" to "bilinear",
        "dscale" to "bilinear",
    )

    /** The properties of a fit mode and a zoom (1 is none), set whenever either changes. */
    fun view(mode: FitMode, zoom: Float): List<Pair<String, String>> {
        val videoZoom = number(log2(zoom.coerceIn(1f, MAX_ZOOM).toDouble()))
        return when (mode) {
            FitMode.Fit -> listOf("keepaspect" to "yes", "panscan" to "0.0", "video-zoom" to videoZoom)
            FitMode.Fill -> listOf("keepaspect" to "yes", "panscan" to "1.0", "video-zoom" to videoZoom)
            // mpv ignores the zoom when it does not keep the aspect.
            FitMode.Stretch -> listOf("keepaspect" to "no", "panscan" to "0.0", "video-zoom" to "0.0")
        } + subtitlesOnScreen
    }

    /**
     * `sub-pos` for subtitles raised by [raised] of the screen's height: a whole percent (mpv takes
     * no fraction), 100 at the bottom, rounded up so a subtitle never ends under the edge it must
     * clear. Unlike `sub-margin-y`, it is a share of the screen, so no unit to convert, and it moves
     * ASS dialogue too while signs placed by `\pos` stay where the file puts them.
     */
    fun subtitlePosition(raised: Float): String = (100 - ceil(raised.coerceIn(0f, 1f) * 100).toInt()).toString()

    /**
     * The fontconfig file libass reads: the phone's own fonts (Roboto for plain subtitles, Noto
     * for every other script), indexed once into the app's cache. Fonts an ASS file embeds come
     * first, as anywhere.
     */
    fun fontsConf(cacheDir: String): String = """
        <?xml version="1.0"?>
        <!DOCTYPE fontconfig SYSTEM "fonts.dtd">
        <fontconfig>
          <dir>/system/fonts</dir>
          <dir>/product/fonts</dir>
          <cachedir>$cacheDir</cachedir>
          <alias>
            <family>sans-serif</family>
            <prefer><family>Roboto</family><family>Noto Sans</family></prefer>
          </alias>
        </fontconfig>
    """.trimIndent() + "\n"

    /** A number as mpv reads it, whatever the phone's language (never `0,5`). */
    fun number(value: Double): String = String.format(Locale.ROOT, "%.3f", value)
}
