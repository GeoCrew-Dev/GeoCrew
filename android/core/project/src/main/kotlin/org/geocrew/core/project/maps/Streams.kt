package org.geocrew.core.project.maps

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** What comes next, [most] bytes of it at most: InputStream.readNBytes, which Android has from 13 on only. */
fun InputStream.readUpTo(most: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (out.size() < most) {
        val n = read(buffer, 0, minOf(buffer.size, most - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
