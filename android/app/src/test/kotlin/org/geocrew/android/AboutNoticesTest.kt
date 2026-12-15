package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

// What the About page must say about the data the app carries, in both languages.
class AboutNoticesTest {
    private fun string(values: String, name: String): String {
        val file = File("src/main/res/$values/strings.xml")
        val found = Regex("""<string name="$name">(.*?)</string>""").find(file.readText())
        return checkNotNull(found) { "no $name in ${file.path}" }.groupValues[1]
    }

    @Test
    fun theEpsgDatasetIsCreditedToIogpWithItsTerms() {
        for (values in listOf("values", "values-zh")) {
            val body = string(values, "about_crs_data_body")
            assertTrue("IOGP" in body && "EPSG" in body, "$values: the owner named, as the EPSG terms of use ask (6.4)")
            assertTrue("epsg.org" in body, "$values: where the terms are, as they are to be made known (6.1)")
        }
    }
}
