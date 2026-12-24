package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy

class LineWalkingTest {
    private fun parts(geometry: String) = linePartsOf(Json.parseToJsonElement("""{"type": "Feature", "geometry": $geometry}""").jsonObject)

    @Test
    fun linesOfOneAndSeveralPartsAreWalkedAndNothingElse() {
        assertEquals(listOf(listOf(Xy(1.0, 2.0), Xy(3.0, 4.0))), parts("""{"type": "LineString", "coordinates": [[1, 2, 400], [3, 4]]}"""))
        assertEquals(
            listOf(listOf(Xy(1.0, 2.0), Xy(3.0, 4.0)), listOf(Xy(5.0, 6.0), Xy(7.0, 8.0))),
            parts("""{"type": "MultiLineString", "coordinates": [[[1, 2], [3, 4]], [[9, 9]], [[5, 6], [7, 8]]]}"""),
        )
        for (none in listOf("""{"type": "Point", "coordinates": [1, 2]}""", """{"type": "Polygon", "coordinates": [[[1, 2], [3, 4], [5, 6], [1, 2]]]}""", """{"type": "LineString", "coordinates": [[1, 2]]}""", """{"type": "LineString", "coordinates": []}""", "null")) assertNull(parts(none), none)
        assertNull(linePartsOf(null))
    }

    @Test
    fun walkedFromItsOtherEndTheWholeOfItIsTurnedRound() {
        val line = LineToWalk("测区", "路线", listOf(listOf(Xy(1.0, 1.0), Xy(2.0, 2.0)), listOf(Xy(5.0, 5.0), Xy(6.0, 6.0), Xy(7.0, 7.0))))
        assertEquals(listOf(listOf(Xy(7.0, 7.0), Xy(6.0, 6.0), Xy(5.0, 5.0)), listOf(Xy(2.0, 2.0), Xy(1.0, 1.0))), line.reversed().parts)
        assertEquals(line, line.reversed().reversed())
    }

    @Test
    fun theMapGetsEachLine() {
        assertEquals("""{"type":"FeatureCollection","features":[]}""", linesGeoJson(emptyList()))
        assertEquals(
            """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{"type":"LineString","coordinates":[[1.5,2.0],[3.0,4.0]]}}]}""",
            linesGeoJson(listOf(listOf(Xy(1.5, 2.0), Xy(3.0, 4.0)))),
        )
    }
}
