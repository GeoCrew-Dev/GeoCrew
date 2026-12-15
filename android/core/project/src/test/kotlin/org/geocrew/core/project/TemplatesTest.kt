package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TemplatesTest {
    @Test
    fun eachOfTheThreeKindsHasItsTemplateAndNothingElseDoes() {
        assertEquals(Templates.FIELD_POINT, Templates.forGeometry("POINT"))
        assertEquals(Templates.FIELD_LINE, Templates.forGeometry("LINESTRING"))
        assertEquals(Templates.FIELD_POLYGON, Templates.forGeometry("POLYGON"))
        for (other in listOf("MULTIPOINT", "point", "", "GEOMETRY", "POINT ")) assertNull(Templates.forGeometry(other), other)
    }

    @Test
    fun aPartIsNamedInChineseForAnyChineseAndInEnglishOtherwise() {
        assertEquals("点", Templates.partName("POINT", "zh"))
        assertEquals("线", Templates.partName("LINESTRING", "zh-TW"))
        assertEquals("面", Templates.partName("POLYGON", "zh-CN"))
        assertEquals("points", Templates.partName("POINT", "en"))
        assertEquals("lines", Templates.partName("LINESTRING", ""))
        assertEquals("areas", Templates.partName("POLYGON", "fr"))
    }
}
