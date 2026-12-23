package org.geocrew.storage

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.geocrew.nativelib.GeoCrewNative

/** Rasters made for the tests from numbers they know. */
internal object TestRasters {
    /** A GeoTIFF's geotransform of 30 m pixels in EPSG:32650, north up from 400000, 4400000. */
    const val UP = "400000, 30, 0, 4400000, 0, -30"

    /** The number that says no data. */
    const val NO_DATA = -9999.0

    /**
     * Writes a GeoTIFF into [file], [width] by [height] pixels of [type] (Int16 or Float32) in EPSG:32650 laid out by
     * [transform], each pixel's number as [stored] gives it by column and line, with a scale and offset when given;
     * [noData] as the file is to write it.
     */
    fun make(
        file: File, type: String, width: Int, height: Int, transform: String = UP, scale: Double? = null, offset: Double? = null, noData: String = "-9999",
        stored: (Int, Int) -> Double,
    ): File {
        val size = if (type == "Int16") 2 else 4
        val bytes = ByteBuffer.allocate(size * width * height).order(ByteOrder.LITTLE_ENDIAN)
        for (l in 0 until height) for (c in 0 until width) stored(c, l).let { if (type == "Int16") bytes.putShort(it.toInt().toShort()) else bytes.putFloat(it.toFloat()) }
        val raw = File(file.parentFile, "numbers.raw").apply { writeBytes(bytes.array()) }
        val vrt = File(file.parentFile, "numbers.vrt").apply {
            writeText(
                """<VRTDataset rasterXSize="$width" rasterYSize="$height"><SRS>EPSG:32650</SRS><GeoTransform>$transform</GeoTransform>""" +
                    """<VRTRasterBand dataType="$type" band="1" subClass="VRTRawRasterBand"><NoDataValue>$noData</NoDataValue>""" +
                    (offset?.let { "<Offset>$it</Offset>" } ?: "") + (scale?.let { "<Scale>$it</Scale>" } ?: "") +
                    """<SourceFilename relativeToVRT="1">${raw.name}</SourceFilename><ImageOffset>0</ImageOffset><PixelOffset>$size</PixelOffset>""" +
                    """<LineOffset>${size * width}</LineOffset><ByteOrder>LSB</ByteOrder></VRTRasterBand></VRTDataset>""",
            )
        }
        try {
            GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", vrt.path, file.path))
        } finally {
            raw.delete()
            vrt.delete()
        }
        return file
    }
}
