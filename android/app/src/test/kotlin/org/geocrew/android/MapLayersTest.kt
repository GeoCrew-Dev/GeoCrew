package org.geocrew.android

import kotlin.test.assertEquals
import org.junit.Test

class MapLayersTest {
    @Test
    fun aLabelLayerForAZoomIsNamedAfterItAndTheAlwaysShownOneIsTheBase() {
        assertEquals("geocrew-point-labels", labelLayer(POINT_LABELS, 0))
        assertEquals("geocrew-point-labels-z12", labelLayer(POINT_LABELS, 12))
        assertEquals("$SHAPE_LABELS-line-z16", labelLayer("$SHAPE_LABELS-line", 16))
        // Every zoom labels can be set to show from gets a layer name of its own.
        assertEquals(MapLabels.ZOOMS.size, MapLabels.ZOOMS.map { labelLayer(POINT_LABELS, it) }.toSet().size)
    }

    @Test
    fun aCountSaysHowManyAFilterLetsThrough() {
        assertEquals("340 个点", ofAll(null, "340 个点"))
        assertEquals("12 / 340 个点", ofAll(12, "340 个点"))
        assertEquals("0 / 1", ofAll(0, "1"), "a filter nothing meets is on all the same")
    }
}
