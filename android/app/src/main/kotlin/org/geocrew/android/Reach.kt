package org.geocrew.android

/**
 * Which of the internet's servers do not answer, so that the map does not
 * wait in line for them. MapLibre has at most twenty requests under way, those
 * for the project's own rasters among them (see RasterTiles): with a weak
 * signal each one to the basemap's server took 20 seconds to fail, and the
 * rasters, which are on the phone, waited behind them.
 *
 * After a server did not answer, one request in each [rest] milliseconds
 * tries it again; the others are turned away at once, until it answers.
 */
internal class Reach(private val rest: Long, private val clock: () -> Long) {
    private val silent = HashMap<String, Long>()

    /** Whether a request may go to [host] now. */
    @Synchronized
    fun ask(host: String): Boolean {
        val since = silent[host] ?: return true
        val now = clock()
        if (now - since < rest) return false
        silent[host] = now // this one tries; the others wait for what it finds
        return true
    }

    /** [host] did not answer. */
    @Synchronized
    fun silent(host: String) {
        silent[host] = clock()
    }

    /** [host] answered, whatever it said. Whether it had been silent until now. */
    @Synchronized
    fun answered(host: String): Boolean = silent.remove(host) != null
}
