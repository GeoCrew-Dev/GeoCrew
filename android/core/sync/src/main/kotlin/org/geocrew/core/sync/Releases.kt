package org.geocrew.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * A version as protocol/docs/releases.md (section 1) compares them: major,
 * minor and patch as numbers; with the same numbers one with a [suffix]
 * (0.3.0-nightly.12) comes before one without, and two suffixes go part by
 * part as semantic versioning has it: nightly.9 before nightly.10.
 */
data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int, val suffix: String? = null) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int {
        val numbers = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
        if (numbers != 0) return numbers
        return when {
            suffix == other.suffix -> 0
            suffix == null -> 1
            other.suffix == null -> -1
            else -> comparePre(suffix, other.suffix)
        }
    }

    /** Whether this is a nightly build's (releases.md 4.1): nightly.12. */
    val nightly: Boolean get() = suffix?.startsWith("nightly.") == true

    // Two suffixes' dot-separated parts one by one: numbers as numbers and before words; with equal parts, the shorter first.
    private fun comparePre(a: String, b: String): Int {
        val ap = a.split('.')
        val bp = b.split('.')
        for (i in 0 until minOf(ap.size, bp.size)) {
            val x = ap[i].toLongOrNull()
            val y = bp[i].toLongOrNull()
            val c = when {
                x != null && y != null -> x.compareTo(y)
                x != null -> -1
                y != null -> 1
                else -> ap[i].compareTo(bp[i])
            }
            if (c != 0) return c
        }
        return ap.size.compareTo(bp.size)
    }

    override fun toString(): String = "$major.$minor.$patch" + (suffix?.let { "-$it" } ?: "")

    companion object {
        private val PATTERN = Regex("""v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.\-]+))?""")

        /** [text] as a version, a v before it allowed; null for one that is none (dev, a commit's hash): a development build. */
        fun of(text: String): ReleaseVersion? {
            val m = PATTERN.matchEntire(text.trim()) ?: return null
            val (major, minor, patch) = (1..3).map { m.groupValues[it].toIntOrNull() ?: return null }
            return ReleaseVersion(major, minor, patch, m.groupValues[4].ifEmpty { null })
        }
    }
}

/**
 * A release of a component as an update feed has it: its [version], tag,
 * name, notes (Markdown), page, files by name with their addresses and
 * sizes, and when it was [published] (RFC 3339), when the feed says.
 */
data class Release(
    val version: ReleaseVersion,
    val tag: String,
    val name: String,
    val notes: String,
    val page: String,
    val files: Map<String, String>,
    val sizes: Map<String, Long> = emptyMap(),
    val published: String? = null,
)

/**
 * Finding a component's newest release in an update feed, as
 * protocol/docs/releases.md (section 3) has it: a list of releases in the
 * form of GitHub's, every component's mixed, or a single release.
 */
object Releases {
    /** The default feed: the main repository's releases on GitHub. */
    const val FEED = "https://api.github.com/repos/GeoCrew-Dev/GeoCrew/releases?per_page=100"

    /** How many pages of a list are read for a component's release. */
    const val PAGES = 5

    /**
     * The newest release of the component whose tags start with [prefix]
     * (android-v) in feed page [body]: drafts skipped, and prereleases but
     * for nightly builds on the [nightly] channel in a list (releases.md
     * 4.1). In a single release, a tag of only v counts too. Null for none here, or a
     * body that is no feed.
     */
    fun newest(body: String, prefix: String, nightly: Boolean = false): Release? {
        val json = runCatching { Json.parseToJsonElement(body) }.getOrNull() ?: return null
        val single = json is JsonObject
        val items = when (json) {
            is JsonArray -> json.mapNotNull { it as? JsonObject }
            is JsonObject -> listOf(json)
            else -> return null
        }
        return items.mapNotNull { o ->
            if (o.flag("draft")) return@mapNotNull null
            val tag = o.text("tag_name") ?: return@mapNotNull null
            val bare = when {
                tag.startsWith(prefix) -> tag.removePrefix(prefix)
                single && tag.startsWith("v") -> tag.removePrefix("v")
                else -> return@mapNotNull null
            }
            val version = ReleaseVersion.of(bare) ?: return@mapNotNull null
            // A single release that is a prerelease is skipped even on the nightly channel: such feeds give no nightly builds (releases.md 3, 4.1).
            if (o.flag("prerelease") && (single || !(nightly && version.nightly))) return@mapNotNull null
            val assets = (o["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { it.text("name") != null }
            val files = assets.mapNotNull { a -> a.text("browser_download_url")?.let { a.text("name")!! to it } }.toMap()
            val sizes = assets.mapNotNull { a -> (a["size"] as? JsonPrimitive)?.longOrNull?.let { a.text("name")!! to it } }.toMap()
            Release(version, tag, o.text("name") ?: tag, o.text("body").orEmpty(), o.text("html_url").orEmpty(), files, sizes, o.text("published_at"))
        }.maxByOrNull { it.version }
    }

    /**
     * Whether an app of version [app] and a server of version [server] go
     * together (releases.md section 6): before 1.0 the same major and minor,
     * after it the same major. Null when either is no release, as a
     * development build's: then nothing is said.
     */
    fun sameSeries(app: String, server: String): Boolean? {
        val a = ReleaseVersion.of(app) ?: return null
        val s = ReleaseVersion.of(server) ?: return null
        return a.major == s.major && (a.major >= 1 || a.minor == s.minor)
    }

    /** The next page's address in a [link] header (rel="next"), if any. */
    fun nextPage(link: String?): String? = link?.split(',')?.firstNotNullOfOrNull { part ->
        val m = Regex("""<([^>]+)>\s*;.*\brel="?next"?""").find(part.trim())
        m?.groupValues?.get(1)
    }

    /** A SHA256SUMS file's hashes by file name, lower case: "hash  name" lines, the name maybe after a *. */
    fun sums(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val m = Regex("""([0-9A-Fa-f]{64}) [ *]?\*?(.+)""").matchEntire(line.trim()) ?: return@mapNotNull null
        m.groupValues[2].trim() to m.groupValues[1].lowercase()
    }.toMap()

    /**
     * The newest release of the component with tag [prefix], reading [feed]
     * by [get] (an address to its status, body and Link header) page by page
     * until a page has one, at most [PAGES]. Null when there is none yet,
     * the feed answering 404 too.
     */
    fun find(feed: String, prefix: String, nightly: Boolean = false, get: (String) -> Reply): Release? {
        var url: String? = feed
        repeat(PAGES) {
            val page = url ?: return null
            val reply = get(page)
            if (reply.status == 404) return null
            check(reply.status in 200..299) { "the update feed answered ${reply.status}" }
            newest(reply.body, prefix, nightly)?.let { return it }
            url = nextPage(reply.headers.entries.firstOrNull { it.key.equals("Link", ignoreCase = true) }?.value)
        }
        return null
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
}
