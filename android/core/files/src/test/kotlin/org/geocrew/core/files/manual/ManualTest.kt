package org.geocrew.core.files.manual

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The manual itself (manual/ in the repository) is held to what the app needs of it, and searched. */
class ManualTest {
    private val folder = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "manual") }.first { File(it, "zh/README.md").isFile }

    // As the app is built with it: by number.
    private fun manual(language: String): Manual = Manual.of(
        File(folder, language).listFiles { f -> f.name.endsWith(".md") }!!.associate { it.name to it.readText() },
    )

    private val zh = manual("zh")
    private val en = manual("en")

    @Test
    fun bothLanguagesHaveTheSameSections() {
        assertEquals((0..13).toList(), zh.chapters.map { it.number })
        assertEquals(zh.chapters.map { it.number }, en.chapters.map { it.number })
        for (c in zh.chapters) assertEquals(c.sections.map { it.level }, en.chapter(c.number)!!.sections.map { it.level }, "chapter ${c.number}: a heading is missing in one language, or of another level")
    }

    @Test
    fun everyPagesHelpIsThere() {
        for (h in Help.entries) assertTrue(h.section(zh) > 0, "no section \"${h.heading}\" in chapter ${h.chapter}, for $h")
    }

    @Test
    fun linksLeadToChaptersThatAreThere() {
        for (m in listOf(zh to "zh", en to "en")) for (c in m.first.chapters) for (s in c.blocks.flatMap { it.spans }) {
            val to = s.link?.takeUnless { ':' in it } ?: continue
            assertTrue(File(folder, "${m.second}/${to.substringBefore('#')}").exists(), "chapter ${c.number}: $to")
        }
    }

    /** Each picture the manual has a place for is one a walk through the app takes, and is there in both languages (manual/pictures.tsv). */
    @Test
    fun picturesAreTakenByTheWalks() {
        val table = File(folder, "pictures.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        val place = Regex("""<!-- (?:截图|Screenshot) ([a-z-]+)(?:：|: ).+ -->|^!\[.+]\(pic/([a-z-]+)\.webp\)$""", RegexOption.MULTILINE)
        for (language in listOf("zh", "en")) {
            val pages = File(folder, language).listFiles { f -> f.name.endsWith(".md") }!!.sorted().joinToString("\n") { it.readText() }
            assertEquals(table.keys.sorted(), place.findAll(pages).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }.sorted().toList(), language)
            for (name in Regex("""\(pic/([^)]+)\)""").findAll(pages).map { it.groupValues[1] }) assertTrue(File(folder, "$language/pic/$name").isFile, "$language/pic/$name")
        }
        val walks = File(folder, "../android/app/src/androidTest").walkTopDown().filter { it.extension == "kt" }.associate { it.nameWithoutExtension to it.readText() }
        for ((name, walk) in table) {
            val (type, test, picture) = Regex("""(\w+)\.(\w+)/([a-z0-9-]+)""").matchEntire(walk)!!.destructured
            val text = assertNotNull(walks[type], "$name: no $type")
            assertTrue("fun $test()" in text && "shot(\"$picture\")" in text, "$name: $walk is not taken")
        }
    }

    @Test
    fun findsWhatIsSearchedFor() {
        fun first(q: String, m: Manual = zh) = m.find(q).firstOrNull()?.let { it.chapter.number to it.chapter.sections[it.section].title }
        assertEquals(4 to "测产状", first("测产状"))
        // Two words, apart: both must be there.
        assertTrue(first("shapefile 乱码")!!.second.contains("Shapefile"))
        // Full-width letters and capitals are the same letters.
        assertEquals(zh.find("KMZ").size, zh.find("ｋｍｚ").size)
        assertTrue(zh.find("KMZ").isNotEmpty())
        // A question, typed as it is asked.
        assertTrue(first("怎么测产状？")!!.second.contains("产状"), first("怎么测产状？").toString())
        assertTrue(zh.find("手机丢了怎么办").any { it.chapter.number == 9 && it.chapter.sections[it.section].title == "手机丢了" })
        assertTrue(first("how do I join a team", en)!!.first == 9, first("how do I join a team", en).toString())
        // In another form than the manual has it, and with the words a question is asked with.
        assertEquals(2 to "Deleting a project", first("how do I delete a project", en))
        assertEquals(2 to "Deleting a project", first("deleted projects", en))
        assertEquals(en.find("copy").map { it.section }.toSet(), (en.find("copy") + en.find("copies")).map { it.section }.toSet())
        assertEquals(emptyList(), zh.find("  ，"))
        assertEquals(emptyList(), en.find("xyzzy"))
    }

    @Test
    fun marksWhatWasFoundInThePassage() {
        val m = Manual.of(mapOf("01.md" to "# 一\n\n## 甲\n\n很长的一段话说着别的事情，说了很久很久很久很久以后才说到产状，然后倾角ＡＢ。\n"))
        val f = m.find("产状 ab").single()
        assertEquals(listOf("产状", "ＡＢ"), f.marks.map { f.passage.substring(it) })
        assertTrue(f.passage.startsWith("…"))
        val e = Manual.of(mapOf("01.md" to "# One\n\n## A\n\nDeleting it, after mapping the lining of a line. Not undeletable.\n"))
        assertEquals(listOf("Deleting", "lining", "line"), e.find("deleted lines").single().let { it.marks.map { m -> it.passage.substring(m) } })
        assertEquals(listOf("mapping"), e.find("mapped").single().let { it.marks.map { m -> it.passage.substring(m) } })
    }
}
