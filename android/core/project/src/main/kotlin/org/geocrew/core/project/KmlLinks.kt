package org.geocrew.core.project

/**
 * The KMLs a KMZ's main one leads to. Some KMZs keep nothing in doc.kml but
 * NetworkLinks, each to another KML in the KMZ, which may link on. Which of
 * them are read, and in what order, is settled here; taking them out of the
 * KMZ and reading their links is the caller's.
 */
object KmlLinks {
    /** How many links deep a KML is still read (doc.kml itself is at 0), and how many linked KMLs are. */
    const val MAX_DEPTH = 5
    const val MAX_FILES = 100

    /** Where a link leads. */
    sealed interface Target {
        /** To the web: not fetched. */
        data class Web(val address: String) : Target

        /** To what the KMZ does not hold, or to nothing that is read: a path out of the KMZ, one of the device's, another format. */
        data class Nowhere(val link: String) : Target

        /** To the KMZ's KML at [path], its name in the KMZ. */
        data class Inside(val path: String) : Target
    }

    /**
     * The KMLs to read, by their paths in the KMZ, the main one first: then
     * those it links to in the order it names them, then theirs. [onWeb]
     * links lead to the web, and [leftOut] to KMLs that are not there, cannot
     * be read, or are past [MAX_DEPTH] or [MAX_FILES]; a link named twice counts once.
     */
    data class Followed(val files: List<String>, val onWeb: Int, val leftOut: Int)

    /**
     * Follows [main]'s links. [read] gives the links written in the KML at a
     * path, or null when it cannot be taken out; it is called once for a path,
     * so KMLs that link to each other, or to themselves, come once. Null when
     * [main] itself cannot be read.
     */
    fun follow(main: String, target: (from: String, link: String) -> Target, read: (String) -> List<String>?): Followed? {
        val web = HashSet<String>()
        val missed = HashSet<String>()
        val files = arrayListOf(main)
        val seen = hashSetOf(main)
        var level = listOf(main to (read(main) ?: return null))
        var depth = 0
        while (level.isNotEmpty()) {
            depth++
            val next = ArrayList<Pair<String, List<String>>>()
            for ((from, links) in level) for (link in links) {
                when (val to = target(from, link)) {
                    is Target.Web -> web += to.address
                    is Target.Nowhere -> missed += to.link
                    is Target.Inside -> when {
                        to.path in seen -> {}
                        depth > MAX_DEPTH || files.size > MAX_FILES -> missed += to.path
                        else -> {
                            seen += to.path
                            val further = read(to.path)
                            if (further == null) {
                                missed += to.path
                            } else {
                                files += to.path
                                next += to.path to further
                            }
                        }
                    }
                }
            }
            level = next
        }
        return Followed(files, web.size, missed.size)
    }

    /**
     * What the layers of several KMLs are called together: each KML is given
     * as the name of its file and its layers' own names. A layer whose folder
     * has no name (GDAL's "Layer #0") goes by its file's; one called as an
     * earlier one gets a number. No two names are alike, whatever the case.
     */
    fun names(files: List<Pair<String, List<String>>>): List<List<String>> {
        val taken = HashSet<String>()
        return files.map { (file, layers) ->
            layers.map { layer ->
                val base = if (UNNAMED.matches(layer)) file else layer
                generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { taken.add(it.lowercase()) }
            }
        }
    }

    private val UNNAMED = Regex("""Layer #\d+""")
}
