package org.geocrew.android.walk.map

import org.geocrew.android.walk.Look
import org.junit.Assume.assumeTrue

/**
 * Goes on in one Chinese and one English of the four looks only: the walks of the map take the emulators half as long so, and
 * each look still has its share of them. For a walk at its beginning.
 */
internal fun Look.oneOf(chinese: Look, english: Look) = assumeTrue(this == chinese || this == english)
