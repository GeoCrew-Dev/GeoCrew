package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaseNamesTest {
    @Test
    fun aPicturesNameSaysWhatIsOnIt() {
        assertEquals("#3d3a36" to listOf("昆仑山 Kunlun"), BaseNames.read("place:#3d3a36=昆仑山 Kunlun"))
        // A name may hold what parts the others.
        assertEquals("#3d3a36" to listOf("A-b=c"), BaseNames.read("place:#3d3a36=A-b=c"))
        assertEquals("#3d3a36" to emptyList(), BaseNames.read("place:#3d3a36="))
        assertEquals("#3d3a36" to emptyList(), BaseNames.read("place:#3d3a36=  \n "))
        assertNull(BaseNames.read("label:x:y"))
        assertNull(BaseNames.read("place:"))
    }

    @Test
    fun aLongNameTakesTwoLinesButNotAlongARoad() {
        assertEquals("#3d3a36" to listOf("Xinjiang Uygur", "Autonomous Region"), BaseNames.read("place:#3d3a36=Xinjiang Uygur Autonomous Region"))
        assertEquals("#3d3a36" to listOf("Beijing-Hong Kong-Macau Expressway"), BaseNames.read("place:#3d3a36-Beijing-Hong Kong-Macau Expressway"))
        assertEquals("#3d3a36" to listOf("某某某某某某某某某某某某某某某某某某某某"), BaseNames.read("place:#3d3a36=" + "某".repeat(20)))
    }
}
