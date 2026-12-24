package org.geocrew.core.project.maps

import java.io.IOException
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.maps.MapService.Why
import org.geocrew.core.project.maps.MapService.Wrong

class MapServiceTest {
    private fun read(text: String, asked: String = "https://maps.example.org/wmts?SERVICE=WMTS&REQUEST=GetCapabilities", keys: List<String> = emptyList()) =
        MapService.read(text.byteInputStream(), asked, keys)

    private fun MapService.map(name: String) = assertNotNull(layers.single { it.name == name }.source("1", "图", listOf(Credit("甲"))), name)

    private fun matrix(id: String, scale: Double, corner: String, columns: Int, rows: Int) = "<TileMatrix><ows:Identifier>$id</ows:Identifier><ScaleDenominator>$scale</ScaleDenominator>" +
        "<TopLeftCorner>$corner</TopLeftCorner><TileWidth>256</TileWidth><TileHeight>256</TileHeight><MatrixWidth>$columns</MatrixWidth><MatrixHeight>$rows</MatrixHeight></TileMatrix>"

    private fun wmts(layers: String, sets: String, operations: String = "", encoding: String = "UTF-8") = """<?xml version="1.0" encoding="$encoding"?>
        <!-- <Layer> -->
        <Capabilities xmlns="http://www.opengis.net/wmts/1.0" xmlns:ows="http://www.opengis.net/ows/1.1" xmlns:xlink="http://www.w3.org/1999/xlink" version="1.0.0">
        <ows:ServiceIdentification><ows:Title>某省地图服务</ows:Title></ows:ServiceIdentification><ows:ServiceProvider><ows:ProviderName>某省地理信息中心</ows:ProviderName></ows:ServiceProvider>
        $operations<Contents>$layers$sets</Contents></Capabilities>"""

    private fun getTile(href: String) = """<ows:OperationsMetadata><ows:Operation name="GetCapabilities"><ows:DCP><ows:HTTP><ows:Get xlink:href="https://no.example.org/"/></ows:HTTP></ows:DCP></ows:Operation>
        <ows:Operation name="GetTile"><ows:DCP><ows:HTTP><ows:Get xlink:href="$href"><ows:Constraint name="GetEncoding"><ows:AllowedValues><ows:Value>KVP</ows:Value></ows:AllowedValues></ows:Constraint></ows:Get></ows:HTTP></ows:DCP></ows:Operation></ows:OperationsMetadata>"""

    // As Tianditu's img_c says it (its levels 1 to 3 here): degrees, north first, http where it is asked by https, no word of the key.
    private val tianditu = wmts(
        """<Layer><ows:Title>img</ows:Title><ows:Abstract>img</ows:Abstract><ows:Identifier>img</ows:Identifier><ows:WGS84BoundingBox><ows:LowerCorner>-180.0 -90.0</ows:LowerCorner><ows:UpperCorner>180.0 90.0</ows:UpperCorner></ows:WGS84BoundingBox>
        <Style isDefault="true"><ows:Identifier>default</ows:Identifier></Style><Format>tiles</Format><TileMatrixSetLink><TileMatrixSet>c</TileMatrixSet></TileMatrixSetLink></Layer>""",
        "<TileMatrixSet><ows:Identifier>c</ows:Identifier><ows:SupportedCRS>urn:ogc:def:crs:EPSG::4490</ows:SupportedCRS>" +
            matrix("1", 2.958293554545656E8, "90.0 -180.0", 2, 1) + matrix("2", 1.479146777272828E8, "90.0 -180.0", 4, 2) + matrix("3", 7.39573388636414E7, "90.0 -180.0", 8, 4) + "</TileMatrixSet>",
        getTile("http://t0.tianditu.gov.cn/img_c/wmts?"),
    )

    @Test
    fun aGridInDegreesIsRead() {
        val service = read(tianditu, "https://t0.tianditu.gov.cn/img_c/wmts?request=GetCapabilities&service=wmts&tk={key}")
        assertEquals("某省地图服务" to 1, service.title to service.layers.size)
        assertEquals("某省地理信息中心", service.layers[0].credit)
        val map = service.map("img")
        assertEquals(
            "https://t0.tianditu.gov.cn/img_c/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=img&STYLE=default&FORMAT=tiles&TILEMATRIXSET=c&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}&tk={key}",
            map.url,
        )
        val grid = assertNotNull(map.grid)
        // Its level 1 is the world in two tiles, 360 / 512 degrees a pixel: the scale it writes is for 96 pixels to the inch.
        assertEquals(listOf(0.703125, 0.3515625), grid.levels.take(2).map { it.pixel })
        assertEquals(listOf(-180.0, 90.0), listOf(grid.levels[0].left, grid.levels[0].top))
        assertEquals(1 to 3, map.minZoom to map.maxZoom)
        assertEquals("https://t0.tianditu.gov.cn/img_c/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=img&STYLE=default&FORMAT=tiles&TILEMATRIXSET=c&TILEMATRIX=2&TILEROW=1&TILECOL=3&tk=k9", map.tile(grid.levels[1], 3, 1, listOf("k9")))
        assertEquals(map, MapSource.list(MapSource.text(listOf(map))).single(), "kept and read again")
    }

    private fun scale(zoom: Int) = 559082264.0287178 / (1 shl zoom)

    // As GeoServer says it: several grids, the levels' names with the grid's before the number, addresses of both kinds.
    private val geoserver = wmts(
        """<Layer><ows:Title>1:20万地质图</ows:Title><ows:Identifier>地质:geo 200k</ows:Identifier><Style><ows:Identifier>other</ows:Identifier></Style><Style isDefault="true"><ows:Identifier/></Style>
        <Format>application/vnd.mapbox-vector-tile</Format><Format>image/jpeg</Format><Format>image/png</Format>
        <TileMatrixSetLink><TileMatrixSet>EPSG:4326</TileMatrixSet><TileMatrixSetLimits><TileMatrixLimits><TileMatrix>EPSG:4326:0</TileMatrix><MinTileRow>0</MinTileRow></TileMatrixLimits></TileMatrixSetLimits></TileMatrixSetLink>
        <TileMatrixSetLink><TileMatrixSet>EPSG:900913</TileMatrixSet></TileMatrixSetLink>
        <ResourceURL format="image/png" resourceType="tile" template="http://10.1.2.3:8080/geoserver/gwc/rest/{style}/{TileMatrixSet}/{TileMatrix}/{TileRow}/{TileCol}?format=image/png"/></Layer>
        <Layer><ows:Title>矢量</ows:Title><ows:Identifier>v</ows:Identifier><Format>application/vnd.mapbox-vector-tile</Format><TileMatrixSetLink><TileMatrixSet>EPSG:900913</TileMatrixSet></TileMatrixSetLink></Layer>
        <Layer><ows:Title>西安80</ows:Title><ows:Identifier>x</ows:Identifier><Format>image/png</Format><TileMatrixSetLink><TileMatrixSet>xian</TileMatrixSet></TileMatrixSetLink></Layer>
        <Layer><ows:Title>没有网格的</ows:Title><ows:Identifier>n</ows:Identifier><Format>image/png</Format><TileMatrixSetLink><TileMatrixSet>gone</TileMatrixSet></TileMatrixSetLink></Layer>""",
        "<TileMatrixSet><ows:Identifier>EPSG:4326</ows:Identifier><ows:SupportedCRS>urn:ogc:def:crs:EPSG::4326</ows:SupportedCRS>" + matrix("EPSG:4326:0", 2.795411320143589E8, "90.0 -180.0", 2, 1) + "</TileMatrixSet>" +
            "<TileMatrixSet><ows:Identifier>EPSG:900913</ows:Identifier><ows:SupportedCRS>urn:ogc:def:crs:EPSG::900913</ows:SupportedCRS>" +
            (0..12).joinToString("") { matrix("EPSG:900913:$it", scale(it), "-2.003750834E7 2.0037508E7", 1 shl it, 1 shl it) } + "</TileMatrixSet>" +
            "<TileMatrixSet><ows:Identifier>xian</ows:Identifier><ows:SupportedCRS>urn:ogc:def:crs:EPSG::2383</ows:SupportedCRS>" + matrix("0", 1e6, "0 0", 1, 1) + "</TileMatrixSet>",
        getTile("http://10.1.2.3:8080/geoserver/gwc/service/wmts?"),
    )

    @Test
    fun theMapsOwnGridIsPreferredAndAskedForStraight() {
        val service = read(geoserver, "https://maps.example.org/geoserver/gwc/service/wmts?SERVICE=WMTS&REQUEST=GetCapabilities&authkey={key}", listOf("0123456789"))
        val map = service.map("地质:geo 200k")
        assertNull(map.grid)
        // An address that holds only inside the server's own network becomes the one that was asked.
        assertEquals(
            "https://maps.example.org/geoserver/gwc/service/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=%E5%9C%B0%E8%B4%A8%3Ageo%20200k&STYLE=&FORMAT=image%2Fpng" +
                "&TILEMATRIXSET=EPSG%3A900913&TILEMATRIX=EPSG%3A900913%3A{z}&TILEROW={y}&TILECOL={x}&authkey={key}",
            map.url,
        )
        assertEquals(0 to 12, map.minZoom to map.maxZoom)
        assertEquals(listOf(Why.FORMAT, Why.GRID, Why.GRID), listOf("v", "x", "n").map { n -> service.layers.single { it.name == n }.why })
        assertEquals(listOf("EPSG:2383"), service.layers.single { it.name == "x" }.crs)
        assertNull(service.layers.single { it.name == "v" }.source("1", "", emptyList()))
        // Without a way to ask by name and value, the template.
        val rest = read(geoserver.replace(Regex("<ows:OperationsMetadata>.*</ows:OperationsMetadata>", RegexOption.DOT_MATCHES_ALL), ""), "https://maps.example.org/caps.xml").map("地质:geo 200k")
        assertEquals("https://maps.example.org/geoserver/gwc/rest//EPSG%3A900913/EPSG%3A900913%3A{z}/{y}/{x}?format=image/png", rest.url)
    }

    // As ArcGIS Server says a cache cut in a CGCS2000 zone: the corner north first by the book, east first from others.
    private fun arcgis(corner: String) = wmts(
        """<Layer><ows:Title>dom</ows:Title><ows:Identifier>dom</ows:Identifier><ows:WGS84BoundingBox crs="urn:ogc:def:crs:OGC:2:84"><ows:LowerCorner>113.0 29.5</ows:LowerCorner><ows:UpperCorner>115.0 31.0</ows:UpperCorner></ows:WGS84BoundingBox>
        <Style isDefault="true"><ows:Identifier>default</ows:Identifier></Style><Format>image/jpgpng</Format><TileMatrixSetLink><TileMatrixSet>default028mm</TileMatrixSet></TileMatrixSetLink>
        <Dimension><ows:Identifier>Time</ows:Identifier><Default>2026</Default></Dimension>
        <ResourceURL format="image/jpgpng" resourceType="tile" template="https://gis.example.org/arcgis/rest/services/dom/MapServer/WMTS/tile/1.0.0/dom/{Style}/{Time}/{TileMatrixSet}/{TileMatrix}/{TileRow}/{TileCol}"/></Layer>""",
        "<TileMatrixSet><ows:Identifier>default028mm</ows:Identifier><ows:SupportedCRS>urn:ogc:def:crs:EPSG::4547</ows:SupportedCRS>" +
            matrix("0", 1e6, corner, 200, 200) + matrix("1", 5e5, corner, 400, 400) + "</TileMatrixSet>",
    )

    @Test
    fun aZonesCornerIsRightWhicheverWayItIsWritten() {
        for (corner in listOf("10002100 -5123200", "-5123200 10002100", "1.00021E7 -5123200.0")) {
            val map = read(arcgis(corner), "https://gis.example.org/arcgis/rest/services/dom/MapServer/WMTS/1.0.0/WMTSCapabilities.xml").map("dom")
            val level = assertNotNull(map.grid).levels[0]
            assertEquals(listOf(-5123200.0, 10002100.0, 280.0), listOf(level.left, level.top, level.pixel))
            assertEquals("https://gis.example.org/arcgis/rest/services/dom/MapServer/WMTS/tile/1.0.0/dom/default/2026/default028mm/{z}/{y}/{x}", map.url)
            assertEquals(listOf(113.0, 29.5, 115.0, 31.0), map.bounds)
            // 114 E, 30.25 N is 500000 E, 3347828.8 N in the zone (PROJ): column (500000 + 5123200) / 71680 = 78.4, row (10002100 - 3347828.8) / 71680 = 92.8.
            val block = assertNotNull(map.grid!!.covering(Warp(map.grid!!.crs, 9, 418, 210)))
            assertEquals(true, 78 in block.left..block.right && 92 in block.top..block.bottom, "$block")
        }
    }

    private fun wms(version: String, root: String, layers: String) = """<?xml version="1.0"?><!DOCTYPE WMT_MS_Capabilities SYSTEM "http://x/capabilities_1_1_1.dtd" [ <!ELEMENT VendorSpecificCapabilities EMPTY> ]>
        <$root version="$version" xmlns:xlink="x"><Service><Name>WMS</Name><Title>全国地质图</Title><ContactInformation><ContactPersonPrimary><ContactOrganization>某地质调查中心</ContactOrganization></ContactPersonPrimary></ContactInformation></Service>
        <Capability><Request><GetCapabilities><Format>text/xml</Format><DCPType><HTTP><Get><OnlineResource xlink:href="https://no"/></Get></HTTP></DCPType></GetCapabilities>
        <GetMap><Format>image/jpeg</Format><Format>image/png; mode=8bit</Format><DCPType><HTTP><Get><OnlineResource xlink:href="http://geo.example.org/cgi-bin/mapserv?map=/a/b.map&amp;"/></Get></HTTP></DCPType></GetMap></Request>$layers</Capability></$root>"""

    @Test
    fun layersOfAWmsHaveWhatThoseAboveThemSay() {
        val service = read(
            wms(
                "1.3.0", "WMS_Capabilities",
                """<Layer><Title>全国</Title><CRS>EPSG:4490</CRS><CRS>EPSG:4547</CRS><CRS>EPSG:2383</CRS><EX_GeographicBoundingBox><westBoundLongitude>73</westBoundLongitude><eastBoundLongitude>135</eastBoundLongitude>
                <southBoundLatitude>18</southBoundLatitude><northBoundLatitude>54</northBoundLatitude></EX_GeographicBoundingBox>
                <Layer><Title>地层</Title><Layer queryable="1"><Name>strata,1</Name><Title>1:50万 &amp; 注记</Title><Style><Name>s</Name><Title>不是图层</Title></Style></Layer>
                <Layer><Name>web</Name><CRS>EPSG:3857</CRS><Attribution><Title>© 某某</Title></Attribution></Layer></Layer></Layer>""",
            ),
            "https://geo.example.org/cgi-bin/mapserv?map=/a/b.map&SERVICE=WMS&REQUEST=GetCapabilities",
        )
        assertEquals(listOf("strata,1", "web"), service.layers.map { it.name })
        val strata = service.layers[0]
        assertEquals(listOf("1:50万 & 注记", listOf("全国", "地层"), "某地质调查中心"), listOf(strata.title, strata.groups, strata.credit))
        val map = service.map("strata,1")
        assertEquals("EPSG:4490" to true, map.crs?.code to map.northFirst)
        assertEquals(
            "https://geo.example.org/cgi-bin/mapserv?map=/a/b.map&SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=strata%2C1&STYLES=&FORMAT=image%2Fpng%3B%20mode%3D8bit&CRS=EPSG:4490&WIDTH={width}&HEIGHT={height}&BBOX={bbox}&TRANSPARENT=TRUE",
            map.url,
        )
        assertEquals(listOf(73.0, 18.0, 135.0, 54.0), map.bounds)
        assertEquals(map, MapSource.list(MapSource.text(listOf(map))).single())
        val web = service.map("web")
        assertNull(web.crs)
        assertTrue("CRS=EPSG:3857&WIDTH=256&HEIGHT=256&BBOX={bbox-epsg-3857}" in web.url, web.url)
        assertEquals("© 某某", service.layers[1].credit)
    }

    @Test
    fun anOldWmsIsAskedInItsOwnWords() {
        val service = read(
            wms(
                "1.1.1", "WMT_MS_Capabilities",
                """<Layer><Name>all</Name><Title>所有</Title><SRS>EPSG:4326 EPSG:900913</SRS><LatLonBoundingBox minx="73" miny="18" maxx="135" maxy="54"/><Layer><Name>one</Name></Layer></Layer>
                <Layer><Name>degrees</Name><SRS>EPSG:4326</SRS></Layer><Layer><Name>none</Name><SRS>EPSG:2383</SRS></Layer>""",
            ),
        )
        assertTrue("SRS=EPSG:900913&WIDTH=256" in service.map("one").url && "VERSION=1.1.1" in service.map("one").url)
        assertEquals(false, service.map("degrees").northFirst, "1.1.1 has the longitude first always")
        assertEquals(Why.GRID to listOf("EPSG:2383"), service.layers.last().let { it.why to it.crs })
    }

    private fun wrong(text: String): Wrong = assertFailsWith<MapService.Unreadable>(text.take(80)) { read(text) }.wrong

    @Test
    fun whatIsNoDescriptionSaysWhy() {
        for (other in listOf("", "   ", "404 not found", "{\"error\":1}", "<html><body>请登录</body></html>", "<?xml version='1.0'?><kml/>", "\u0000\u0001\u0002", "<<<<>>>>")) assertEquals(Wrong.NOT_A_SERVICE, wrong(other), other)
        assertEquals(Wrong.REFUSED, wrong("<?xml version='1.0'?><ows:ExceptionReport><ows:Exception exceptionCode='x'><ows:ExceptionText>权限类型错误</ows:ExceptionText></ows:Exception></ows:ExceptionReport>"))
        assertEquals(Wrong.EMPTY, wrong(wmts("", "")))
        for (part in listOf(3, 2)) assertEquals(Wrong.BROKEN, wrong(tianditu.dropLast(tianditu.length / part)), "cut short at $part")
        assertEquals(Wrong.BROKEN, wrong(tianditu.dropLast("</Capabilities>".length)))
        // Numbers that are none: the grid goes, the reason stays right.
        val odd = tianditu.replace(Regex("<ScaleDenominator>[^<]*<"), "<ScaleDenominator>很大<")
        assertNull(read(odd).layers.single().source("1", "", emptyList()))
    }

    @Test
    fun namesInGb2312AreRead() {
        val text = wmts("<Layer><ows:Title>镕城地质图</ows:Title><ows:Identifier>a</ows:Identifier></Layer>", "", encoding = "GB2312")
        assertEquals("镕城地质图", MapService.read(text.toByteArray(charset("GB18030")).inputStream(), "https://a/").layers.single().title)
        assertEquals("镕城地质图", MapService.read(("\uFEFF" + text.replace("GB2312", "utf-8")).byteInputStream(), "https://a/").layers.single().title)
    }

    /** Written to do harm, or simply enormous: neither hangs the app nor fills its memory. */
    @Test(timeout = 60_000)
    fun aHugeOrHarmfulDescriptionEndsSoon() {
        val bomb = "<?xml version='1.0'?><!DOCTYPE Capabilities [<!ENTITY a 'aaaaaaaaaa'>" + (1..30).joinToString("") { "<!ENTITY a$it '&a;&a;&a;&a;&a;&a;&a;&a;&a;&a;'>" } +
            "<!ENTITY f SYSTEM 'file:///etc/passwd'>]>" + tianditu.substringAfter("?>").replace("某省地图服务", "&a30;&f;")
        assertEquals("&a30;&f;", read(bomb).title)
        // Tags without end inside each other, one attribute without end, one stretch of text without end.
        fun endless(start: String, more: String): InputStream = object : InputStream() {
            var at = 0L
            val first = start.toByteArray()
            val then = more.toByteArray()
            override fun read(): Int = (if (at < first.size) first[at.toInt()] else then[((at - first.size) % then.size).toInt()]).toInt().also { at++ }
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { for (i in 0 until len) b[off + i] = read().toByte() }
        }
        for ((start, more) in listOf("<Capabilities>" to "<a>", "<Capabilities " to "a", "<Capabilities a='" to "x", "<Capabilities>" to "x", "<Capabilities " to "a='1' ")) {
            assertFailsWith<IOException>("$start$more...") { MapService.read(endless(start, more), "https://a/") }
        }
        // Forty megabytes of layers: the first thousands of them, in a moment and not much memory.
        val layer = "<Layer><Name>n</Name><Title>${"图".repeat(300)}</Title><SRS>EPSG:3857</SRS></Layer>"
        val many = java.io.SequenceInputStream(
            java.util.Collections.enumeration(
                listOf("<WMT_MS_Capabilities version='1.1.1'><Capability><Layer>".byteInputStream()) + List(40_000) { layer.byteInputStream() } + "</Layer></Capability></WMT_MS_Capabilities>".byteInputStream(),
            ),
        )
        val service = MapService.read(many, "https://a/")
        assertEquals(MapService.MOST_LAYERS to true, service.layers.size to service.more)
        // Only the first hundreds of a list without end are kept: the picture format said last is past them.
        fun formats(n: Int) = MapService.read(("<WMS_Capabilities version='1.3.0'><Capability><Request><GetMap>" + "<Format>x/y</Format>".repeat(n) + "<Format>image/png</Format></GetMap></Request><Layer><Name>n</Name><Title>t</Title><CRS>EPSG:3857</CRS></Layer></Capability></WMS_Capabilities>").byteInputStream(), "https://a/").layers.single().why
        assertEquals(null to MapService.Why.FORMAT, formats(400) to formats(600))
        var asked = 0
        assertFailsWith<IOException>("stopped when nobody waits for it") { MapService.read(endless("<Capabilities>", "<a/>"), "https://a/", stop = { ++asked > 5 }) }
    }

    @Test
    fun theServerIsAskedInTheRightWords() {
        fun asked(typed: String) = MapService.addresses(typed)
        assertEquals(listOf("https://a/geoserver/wms?SERVICE=WMS&REQUEST=GetCapabilities&map=x&tk={key}", "https://a/geoserver/wms?SERVICE=WMTS&REQUEST=GetCapabilities&map=x&tk={key}"), asked(" https://a/geoserver/wms?map=x&layers=1&tk={key}&BBOX=1,2,3,4 "))
        assertEquals("https://t0.tianditu.gov.cn/img_c/wmts?SERVICE=WMTS&REQUEST=GetCapabilities&tk={key}", asked("https://t0.tianditu.gov.cn/img_c/wmts?tk={key}").first())
        for (whole in listOf("https://a/wmts?request=getcapabilities&service=wmts", "https://a/1.0.0/WMTSCapabilities.xml", "https://a/WMTSCapabilities.XML?token={key}")) assertEquals(listOf(whole), asked(whole))
        assertEquals(listOf("https://a/arcgis/rest/services/x/MapServer/WMTS/1.0.0/WMTSCapabilities.xml?token={key}"), asked("https://a/arcgis/rest/services/x/MapServer/?token={key}"))
    }
}
