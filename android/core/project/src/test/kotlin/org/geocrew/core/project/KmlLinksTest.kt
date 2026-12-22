package org.geocrew.core.project

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.core.project.KmlLinks.Followed
import org.geocrew.core.project.KmlLinks.Target
import org.junit.Test

class KmlLinksTest {
    // A KMZ as the links each of its KMLs has; reading one twice, or one it does not hold, shows.
    private fun follow(kmz: Map<String, List<String>?>, main: String = "doc.kml"): Followed? {
        val read = HashSet<String>()
        return KmlLinks.follow(
            main,
            target = { _, link ->
                when {
                    link.startsWith("http") -> Target.Web(link)
                    link !in kmz -> Target.Nowhere(link)
                    else -> Target.Inside(link)
                }
            },
            read = {
                check(read.add(it)) { "$it read twice" }
                kmz.getValue(it)
            },
        )
    }

    @Test
    fun linksAreFollowedInTheOrderTheyAreNamedTheNearerFirst() {
        val kmz = mapOf("doc.kml" to listOf("b.kml", "a.kml"), "b.kml" to listOf("深.kml"), "a.kml" to emptyList(), "深.kml" to emptyList())
        assertEquals(Followed(listOf("doc.kml", "b.kml", "a.kml", "深.kml"), 0, 0), follow(kmz))
        assertEquals(Followed(listOf("doc.kml"), 0, 0), follow(mapOf("doc.kml" to emptyList())), "none")
        assertNull(follow(mapOf("doc.kml" to null)), "the main KML cannot be read")
    }

    @Test
    fun kmlsThatLinkToEachOtherComeOnce() {
        val kmz = mapOf("doc.kml" to listOf("doc.kml", "a.kml", "a.kml"), "a.kml" to listOf("b.kml", "a.kml"), "b.kml" to listOf("a.kml", "doc.kml"))
        assertEquals(Followed(listOf("doc.kml", "a.kml", "b.kml"), 0, 0), follow(kmz))
    }

    @Test
    fun whatIsNotTakenIsCountedOnceEachTheWebApart() {
        val kmz = mapOf(
            "doc.kml" to listOf("http://x/1.kml", "http://x/1.kml", "没有.kml", "坏.kml", "a.kml"),
            "a.kml" to listOf("http://x/2.kml", "没有.kml", "坏.kml"),
            "坏.kml" to null,
        )
        assertEquals(Followed(listOf("doc.kml", "a.kml"), onWeb = 2, leftOut = 2), follow(kmz))
    }

    @Test
    fun fiveLinksDeepAndNoDeeper() {
        // 0 is doc.kml; 1 to 5 are read, 6 is not, though 5 names it; 7 is never heard of.
        val chain = (0..7).associate { i -> name(i) to if (i < 7) listOf(name(i + 1)) else emptyList() }
        assertEquals(Followed((0..5).map(::name), 0, 1), follow(chain))
        // A short way to 6 as well: then it is read, and so is 7.
        assertEquals(Followed(listOf(0, 1, 6, 2, 7, 3, 4, 5).map(::name), 0, 0), follow(chain + (name(0) to listOf(name(1), name(6)))))
    }

    private fun name(i: Int) = if (i == 0) "doc.kml" else "$i.kml"

    @Test
    fun aHundredLinkedKmlsAndNoMore() {
        val all = (1..250).map { "$it.kml" }
        val found = follow(all.associateWith { emptyList<String>() } + ("doc.kml" to all))!!
        assertEquals(101, found.files.size, "doc.kml and a hundred")
        assertEquals(all.take(100), found.files.drop(1))
        assertEquals(150, found.leftOut)
    }

    @Test
    fun layersOfSeveralKmlsGetNamesOfTheirOwn() {
        assertEquals(
            listOf(listOf("路线", "一队"), listOf("路线 2", "路线 2 2", "a"), listOf("A 2", "二队", "二队 2")),
            // The second file has a layer called what the first copy would be; the third has one that differs in case alone.
            KmlLinks.names(listOf("一队" to listOf("路线", "Layer #1"), "x" to listOf("路线", "路线 2", "a"), "二队" to listOf("A", "Layer #0", "Layer #1"))),
        )
        assertEquals(listOf(emptyList(), listOf("Layer #1 号")), KmlLinks.names(listOf("doc" to emptyList(), "x" to listOf("Layer #1 号"))), "only what GDAL makes up")
    }
}
