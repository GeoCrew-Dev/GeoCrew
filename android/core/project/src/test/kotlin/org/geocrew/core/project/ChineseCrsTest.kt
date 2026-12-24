package org.geocrew.core.project

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class ChineseCrsTest {
    @Test
    fun chinasAreCalledByDatumZoneAndMeridian() {
        val names = mapOf(
            "China Geodetic Coordinate System 2000" to "国家 2000 经纬度",
            "Xian 1980" to "西安 80 经纬度",
            "Beijing 1954" to "北京 54 经纬度",
            "New Beijing" to "新北京 54 经纬度",
            "CGCS2000 / 3-degree Gauss-Kruger CM 114E" to "国家 2000 · 3 度带 · 中央经线 114°E",
            "CGCS2000 / 3-degree Gauss-Kruger zone 38" to "国家 2000 · 3 度带 · 38 带（中央经线 114°E）",
            "CGCS2000 / Gauss-Kruger CM 117E" to "国家 2000 · 6 度带 · 中央经线 117°E",
            "Xian 1980 / Gauss-Kruger zone 20" to "西安 80 · 6 度带 · 20 带（中央经线 117°E）",
            "Beijing 1954 / 3-degree Gauss-Kruger CM 75E" to "北京 54 · 3 度带 · 中央经线 75°E",
            // As ArcGIS writes them in a .prj.
            "GCS_China_Geodetic_Coordinate_System_2000" to "国家 2000 经纬度",
            "CGCS2000_3_Degree_GK_Zone_38" to "国家 2000 · 3 度带 · 38 带（中央经线 114°E）",
            "New_Beijing_3_Degree_Gauss_Kruger_CM_132E" to "新北京 54 · 3 度带 · 中央经线 132°E",
            "Xian_1980_GK_CM_117E" to "西安 80 · 6 度带 · 中央经线 117°E",
            "Beijing_1954_GK_Zone_20N" to "北京 54 · 6 度带 · 20 带（中央经线 117°E）",
        )
        assertEquals(names, names.mapValues { ChineseCrs.of(it.key) })
    }

    /** What is not made of these keeps its own name, rather than half of one. */
    @Test
    fun othersKeepTheirNames() {
        for (name in listOf("WGS 84", "WGS 84 / UTM zone 49N", "Beijing 1954 / China Lambert", "CGCS2000 / Nanhai", "Hong Kong 1980 Grid System", "", "CGCS20005")) assertNull(ChineseCrs.of(name), name)
    }
}
