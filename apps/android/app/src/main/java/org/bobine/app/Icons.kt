package org.bobine.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * The app's icons, filled as the desktop's are, drawn here on a 24-unit grid: no icon library for
 * these few. They take the tint they are shown in.
 */
object Icons {
    private fun icon(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            for (d in paths) {
                addPath(pathData = addPathNodes(d), fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd)
            }
        }.build()

    val Back = icon("back", "M20 11H8.4l5.3-5.3L12.3 4.3 4.6 12l7.7 7.7 1.4-1.4L8.4 13H20z")
    val Forward = icon("forward", "M4 11h11.6l-5.3-5.3 1.4-1.4 7.7 7.7-7.7 7.7-1.4-1.4 5.3-5.3H4z")

    /** A chevron down: what unfolds. */
    val Unfold = icon("unfold", "M7.4 8.6L12 13.2l4.6-4.6L18 10l-6 6-6-6z")
    val Search = icon(
        "search",
        "M10.5 3a7.5 7.5 0 1 0 0 15a7.5 7.5 0 1 0 0-15zm0 2.4a5.1 5.1 0 1 1 0 10.2a5.1 5.1 0 1 1 0-10.2z",
        "M15.4 17.1l1.7-1.7 4.6 4.6-1.7 1.7z",
    )
    /** The Home's place in the bar: a house, its door cut out. */
    val Home = icon("home", "M12 2.8l9 7.6V21h-6.5v-6.2h-5V21H3V10.4z")

    /** A favourite (#294), and the Favorites' place in the bar: a heart, filled. */
    val Heart = icon(
        "heart",
        "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z",
    )

    /** Not a favourite: [Heart]'s outline, of [CheckRing]'s stroke. */
    val HeartOutline = icon(
        "heart-outline",
        "M16.5 3c-1.74 0-3.41.81-4.5 2.09C10.91 3.81 9.24 3 7.5 3 4.42 3 2 5.42 2 8.5c0 3.78 3.4 6.86 8.55 11.54L12 21.35l1.45-1.32C18.6 15.36 22 12.28 22 8.5 22 5.42 19.58 3 16.5 3zm-4.4 15.55l-.1.1-.1-.1C7.14 14.24 4 11.39 4 8.5 4 6.5 5.5 5 7.5 5c1.54 0 3.04.99 3.57 2.36h1.87C13.46 5.99 14.96 5 16.5 5c2 0 3.5 1.5 3.5 3.5 0 2.89-3.14 5.74-7.9 10.05z",
    )
    /** In the watchlist (#338): a bookmark, filled. */
    val Bookmark = icon("bookmark", "M6 3h12a1 1 0 0 1 1 1v17l-7-4.6L5 21V4a1 1 0 0 1 1-1z")

    /** Not in the watchlist: [Bookmark]'s outline. */
    val BookmarkOutline = icon("bookmark-outline", "M6 3h12a1 1 0 0 1 1 1v17l-7-4.6L5 21V4a1 1 0 0 1 1-1zM7 5v12.3l5-3.3 5 3.3V5z")

    /** Trailer (#294): a clapperboard, its stick open over its box. */
    val Clapperboard = icon(
        "clapperboard",
        "M3 10.5h18V21H3zm2 2V19h14v-6.5z",
        "M2.7 6.8l17.2-4.5.9 3.3L3.6 10.1zm3.1 1.1l1.9-.5-1.3-1.5-1.9.5zm4.7-1.2l1.9-.5-1.3-1.5-1.9.5zm4.7-1.2l1.9-.5-1.3-1.5-1.9.5z",
    )

    /** A title on the phone (#294): the download arrow, cut out of a filled disc. */
    val Downloaded = icon(
        "downloaded",
        "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zm-1 4h2v5.7l2.2-2.2 1.4 1.4L12 15.5l-4.6-4.6 1.4-1.4L11 11.7zM7.5 16.5h9v1.7h-9z",
    )
    val Star = icon("star", "M12 2.6l2.9 6 6.6.9-4.8 4.6 1.2 6.5L12 17.5l-5.9 3.1 1.2-6.5-4.8-4.6 6.6-.9z")
    val More = icon(
        "more",
        "M12 4a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
        "M12 10a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
        "M12 16a2 2 0 1 0 0 4a2 2 0 1 0 0-4z",
    )
    val Check = icon("check", "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zm-1.4 13.6l-4-4 1.4-1.4 2.6 2.6 5.4-5.4 1.4 1.4z")

    /** A switch that is on, before its word: [Check]'s mark alone. */
    val Tick = icon("tick", "M9.5 17.6l-5.6-5.6 1.5-1.5 4.1 4.1 9.1-9.1 1.5 1.5z")

    /** Takes one choice away: a cross, without [Clear]'s disc. */
    val Cross = icon("cross", "M6.4 5L12 10.6 17.6 5 19 6.4 13.4 12 19 17.6 17.6 19 12 13.4 6.4 19 5 17.6 10.6 12 5 6.4z")

    /** Not watched yet: [Check]'s mark in a ring, not filled. */
    val CheckRing = icon(
        "check-ring",
        "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zm0 2a8 8 0 1 1 0 16a8 8 0 1 1 0-16z",
        "M10.6 15.6l-4-4 1.4-1.4 2.6 2.6 5.4-5.4 1.4 1.4z",
    )

    /** Add: a playlist, a title to one. */
    val Plus = icon("plus", "M11 4h2v7h7v2h-7v7h-2v-7H4v-2h7z")
    val Play = icon("play", "M8 4.5v15l12-7.5z")

    /** Start over (#308): an arrow that turns back to its start, of [CheckRing]'s stroke. */
    val StartOver = icon("start-over", "M12 6V2.5L7 7l5 4.5V8a5.5 5.5 0 1 1-5.5 5.5h-2a7.5 7.5 0 1 0 7.5-7.5z")
    val Pause = icon("pause", "M6 4.5h4.5v15H6zM13.5 4.5H18v15h-4.5z")

    /** Audio and subtitles: a caption box. */
    val Subtitles = icon(
        "subtitles",
        "M4 4.5h16a2 2 0 0 1 2 2v11a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-11a2 2 0 0 1 2-2z" +
            "M5 11.5h4v2H5zM11 11.5h8v2h-8zM5 15h9v2H5zM16 15h3v2h-3z",
    )
    val Settings = icon(
        "settings",
        "M10.3 2h3.4l.6 2.7 1.6.9 2.6-.9 1.7 2.9-2 1.9v5l2 1.9-1.7 2.9-2.6-.9-1.6.9-.6 2.7h-3.4l-.6-2.7-1.6-.9-2.6.9-1.7-2.9 2-1.9 0-5-2-1.9 1.7-2.9 2.6.9 1.6-.9z" +
            "M12 8.6a3.4 3.4 0 1 0 0 6.8a3.4 3.4 0 1 0 0-6.8z",
    )
    val Brightness = icon(
        "brightness",
        "M12 7a5 5 0 1 0 0 10a5 5 0 1 0 0-10z",
        "M11 1h2v3.5h-2zM11 19.5h2V23h-2zM1 11h3.5v2H1zM19.5 11H23v2h-3.5z",
    )
    val Volume = icon(
        "volume",
        "M3 9h4l5-4.5v15L7 15H3z",
        "M14.5 8.5h2v7h-2zM18.5 6h2v12h-2z",
    )
    /** Download: an arrow into a tray. */
    val Download = icon("download", "M11 3h2v9.2l3.3-3.3 1.4 1.4L12 16l-5.7-5.7 1.4-1.4 3.3 3.3z", "M4 18h16v2.5H4z")

    /** A playlist: lines, and a play mark beside the last. */
    val Playlist = icon("playlist", "M3 5h14v2H3zM3 10h14v2H3zM3 15h8v2H3z", "M15 14v7l6-3.5z")

    /** A sort: an arrow up beside an arrow down. */
    val Sort = icon("sort", "M7 4l4 4.2H8V20H6V8.2H3z", "M17 20l-4-4.2h3V4h2v11.8h3z")

    /** Remove: a bin. */
    val Trash = icon("trash", "M9 2.5h6l1 1.5h4v2.2H4V4h4z", "M5.8 8h12.4l-1.1 13.5H6.9z")

    /** An update: two arrows turning. */
    val Update = icon(
        "update",
        "M12 4a8 8 0 0 1 7.4 5H16.5v2H22.5V5h-2v2.4A10 10 0 0 0 2 12h2a8 8 0 0 1 8-8z",
        "M12 20a8 8 0 0 1-7.4-5h2.9v-2H1.5v6h2v-2.4A10 10 0 0 0 22 12h-2a8 8 0 0 1-8 8z",
    )
    val Clear = icon("clear", "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zm3.5 5.1l1.4 1.4-3.5 3.5 3.5 3.5-1.4 1.4-3.5-3.5-3.5 3.5-1.4-1.4 3.5-3.5-3.5-3.5 1.4-1.4 3.5 3.5z")

    // Edit Home (#284): the pencil of its line, the handle that moves a row.
    val Edit = icon("edit", "M3 17.3V21h3.7L17.8 9.9l-3.7-3.7z", "M20.7 7.1a1 1 0 0 0 0-1.4l-2.4-2.4a1 1 0 0 0-1.4 0l-1.8 1.8 3.8 3.8z")
    val Grip = icon("grip", "M4 8h16v2H4z", "M4 14h16v2H4z")

    // The Home's tiles (#384): a library of films, one of series, the collections, Discover.
    /** A strip of film, its sprocket holes and two frames cut out. */
    val Movie = icon(
        "movie",
        "M4 4h16a1.5 1.5 0 0 1 1.5 1.5v13A1.5 1.5 0 0 1 20 20H4a1.5 1.5 0 0 1-1.5-1.5v-13A1.5 1.5 0 0 1 4 4zm.5 2v2.2h2V6zm0 4.9v2.2h2v-2.2zm0 4.9V18h2v-2.2zM17.5 6v2.2h2V6zm0 4.9v2.2h2v-2.2zm0 4.9V18h2v-2.2zM8.5 6v5h7V6zm0 7v5h7v-5z",
    )

    /** A television, its antenna up, its screen cut out. */
    val Television = icon(
        "television",
        "M8.3 2.3L12 5.6l3.7-3.3 1.3 1.4L14.5 6H20a1.5 1.5 0 0 1 1.5 1.5v11A1.5 1.5 0 0 1 20 20H4a1.5 1.5 0 0 1-1.5-1.5v-11A1.5 1.5 0 0 1 4 6h5.5L7 3.7zM4.5 8v10h15V8z",
    )

    /** A stack of cards: the collections. */
    val Stack = icon(
        "stack",
        "M7 3h10v2H7zM5 6.5h14v2H5z",
        "M4.5 10h15A1.5 1.5 0 0 1 21 11.5v8a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 19.5v-8A1.5 1.5 0 0 1 4.5 10z",
    )

    /** A compass, its needle in a ring: Discover. */
    val Compass = icon(
        "compass",
        "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20zm0 2a8 8 0 1 1 0 16a8 8 0 1 1 0-16zm4.8 3.2l-2.9 6.7-6.7 2.9 2.9-6.7z",
    )

    // The Home's menu (#384).
    /** Open a file: a folder. */
    val Folder = icon("folder", "M3 5.5A1.5 1.5 0 0 1 4.5 4H9l2.2 2.5h8.3A1.5 1.5 0 0 1 21 8v10.5a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18.5z")

    /** Sign out: an arrow out of a door. */
    val SignOut = icon("sign-out", "M4 3h9v2H6v14h7v2H4z", "M15.5 6.8L20.7 12l-5.2 5.2-1.4-1.4 2.8-2.8H9v-2h7.9l-2.8-2.8z")

    /** A user with no name to take a letter from: a head and shoulders. */
    val Person = icon("person", "M12 3a4.5 4.5 0 1 0 0 9a4.5 4.5 0 1 0 0-9z", "M3.5 21a8.5 7 0 0 1 17 0z")
}
