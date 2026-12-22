package org.geocrew.core.project

/**
 * The most a tool may make in one layer. The app reads whole layers to draw
 * them, so a layer of more would fill the memory a phone lets it have, and
 * its project would close the app each time it was opened.
 */
object Limits {
    const val FEATURES = 20_000L

    /** Of a layer's lines and areas together. */
    const val VERTICES = 500_000L
}
