package org.geocrew.core.edit

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class FormDraftTest {
    private val folder: File = Files.createTempDirectory("draft").toFile()
    private val file = File(folder, "journals/draft.json")

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private val point = FormDraft(
        FormDraft.Kind.POINT, "a1b2", "露头", 1_766_580_000_000, vertices = listOf(108.7512345 to 34.0012345),
        typed = FormDraft.Typed(mapOf("描述" to "灰岩，\"燧石\"条带\n第二行 <0.5", "倾角" to "4", "空了" to ""), longitude = "108°45′", files = listOf(JsonObject(mapOf("file" to JsonPrimitive("ab"), "name" to JsonPrimitive("照片.jpg"))))),
    )

    @Test
    fun whatWasTypedComesBackAsItWas() {
        val drafts = DraftFile(file)
        assertNull(drafts.read(), "none yet")
        val shape = FormDraft(FormDraft.Kind.DRAWING, "c", "断层", 5, fid = 7, area = true, vertices = listOf(1.5 to 2.0, 3.25 to -4.0))
        for (d in listOf(point, shape, point.copy(kind = FormDraft.Kind.FEATURE, fid = 12, typed = FormDraft.Typed(easting = "586577.7", northing = "379")),
            // A record under it, half filled in, the feature's own form as it was; and one there already, with a photo more.
            FormDraft(FormDraft.Kind.FEATURE, "a", "露头", 5, fid = 7, record = FormDraft.Record("t1", "产状", null, FormDraft.Typed(mapOf("倾向" to "13"), was = mapOf("倾向" to "")))),
            FormDraft(FormDraft.Kind.FEATURE, "a", "露头", 5, fid = 7, typed = point.typed, record = FormDraft.Record("t1", "产状", 3, FormDraft.Typed(files = point.typed!!.files, filesWere = listOf("1")))))) {
            drafts.write(d)
            assertEquals(d, drafts.read())
        }
        drafts.drop()
        assertNull(drafts.read())
        assertEquals(emptyList(), file.parentFile.list().orEmpty().toList())
    }

    @Test
    fun powerLostWhileItIsWrittenLeavesTheOneBefore() {
        val drafts = DraftFile(file)
        drafts.write(point)
        // Half of the next one, beside it.
        val next = point.copy(at = 9).json().toString()
        File(file.path + ".part").writeText(next.take(next.length / 2))
        assertEquals(point, DraftFile(file).read())
        DraftFile(file).write(point.copy(at = 10))
        assertEquals(10, DraftFile(file).read()?.at)
        assertEquals(listOf("draft.json"), file.parentFile.list().orEmpty().toList())
        // No room for the next one: the one before stays.
        file.parentFile.setWritable(false)
        File(file.path + ".part").mkdirs().let { made -> if (made) { assertFails { drafts.write(point) }; assertEquals(10, drafts.read()?.at) } }
        file.parentFile.setWritable(true)
    }

    @Test
    fun oneThatIsNotWholeOrOfALaterVersionIsNone() {
        file.parentFile.mkdirs()
        val whole = point.json().toString()
        for (broken in listOf("", "{", "[]", "null", whole.take(whole.length - 9), whole.replace("\"version\":1", "\"version\":2"), whole.replace("\"point\"", "\"polygon\""), whole.replace("[108.7512345,34.0012345]", "[108.75]"))) {
            file.writeText(broken)
            assertNull(DraftFile(file).read(), broken)
        }
        file.writeBytes(ByteArray(4096))
        assertNull(DraftFile(file).read(), "zeros, as some file systems leave after the power went")
    }

    @Test
    fun aFieldRenamedSinceLeavesWhatWasTypedWithoutAHome() {
        val typed = point.typed!!
        assertEquals(mapOf("描述" to typed.texts.getValue("描述"), "空了" to ""), typed.homeless(listOf("说明", "倾角")))
        assertTrue(FormDraft.Typed().empty && !typed.empty)
    }

    private fun photo(id: String?, file: String) = JsonObject(listOfNotNull(id?.let { "id" to JsonPrimitive(it) }, "file" to JsonPrimitive(file)).toMap())

    /** A teammate's photo that came meanwhile stays, one they took away stays away, and so does one taken away here. */
    @Test
    fun photosAddedMeanwhileAreNotLost() {
        val (a, b, c) = Triple(photo("1", "a"), photo("2", "b"), photo("3", "c"))
        val new = photo(null, "n")
        // Of a and b, b was taken away and one was added.
        val typed = FormDraft.Typed(files = listOf(a, new), filesWere = listOf("1", "2"))
        assertEquals(listOf(a, new), typed.filesOver(listOf(a, b)))
        assertEquals(listOf(a, c, new), typed.filesOver(listOf(a, b, c)))
        assertEquals(listOf(c, new), typed.filesOver(listOf(b, c)))
        // Saved already, power lost before the draft went: not twice. It has an id by then.
        assertEquals(listOf(a, photo("9", "n")), typed.filesOver(listOf(a, photo("9", "n"))))
        // Nothing done to them here.
        assertEquals(listOf(a, c), FormDraft.Typed(mapOf("描述" to "灰岩")).filesOver(listOf(a, c)))
    }

    /** Only a field that has something else than when it was typed into, and than was typed, has been overtaken. */
    @Test
    fun aValueSomebodyChangedMeanwhileIsKnown() {
        val typed = FormDraft.Typed(mapOf("岩性" to "砂岩", "描述" to "风化", "备注" to "x"), was = mapOf("岩性" to "", "描述" to "", "备注" to "y"))
        assertEquals(mapOf("岩性" to "灰岩"), typed.overtaken(mapOf("岩性" to "灰岩", "描述" to "风化", "备注" to "y", "别的" to "z")))
        val draft = FormDraft(FormDraft.Kind.FEATURE, "l1", "露头", 5, 7, typed = typed.copy(files = listOf(photo("1", "a")), filesWere = listOf("1", "2")), before = "m")
        assertEquals(draft, FormDraft.of(draft.json()))
    }
}
