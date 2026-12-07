package org.bobine.app

/** How the picture fills the screen. Pinch to zoom comes on top of Fit and Fill. */
enum class FitMode(val label: String) {
    /** The whole picture, black bands where the screen's shape differs. */
    Fit("Fit"),

    /** The screen filled, the picture cropped. */
    Fill("Fill"),

    /** The screen filled, the picture distorted. */
    Stretch("Stretch");

    fun next(): FitMode = entries[(ordinal + 1) % entries.size]
}
