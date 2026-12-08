package org.geocrew.core.files

import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipFile

/**
 * The encoding a zip's file names are written in. Zips made on Chinese
 * Windows by older software write them in GBK without saying so; read as
 * UTF-8 they come out as nonsense or not at all. Names the zip marks as
 * UTF-8 are read as such whichever is given.
 */
internal object ZipNames {
    private val GBK: Charset = Charset.forName("GBK")

    /** UTF-8 when every name reads as it, else GBK when every name reads as that; null when [zip] cannot be read. */
    fun of(zip: File): Charset? = listOf(Charsets.UTF_8, GBK).firstOrNull { readable(zip, it) }

    private fun readable(zip: File, charset: Charset): Boolean = try {
        // Some readers throw on a name that is not in the charset, others put U+FFFD in its place.
        ZipFile(zip, charset).use { z -> z.entries().asSequence().none { '�' in it.name } }
    } catch (_: Exception) {
        false
    }
}
