package org.geocrew.android

import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapService
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.MapTiler
import org.geocrew.core.project.maps.TileJson
import org.geocrew.core.project.maps.TilePack
import org.geocrew.core.project.maps.readUpTo

/**
 * The maps the user has on this phone to show under their layers (ADR 0015), as
 * actions: listed, added and taken off. A key never goes through one: the
 * screen where it is typed offers it to [maps], and an address with a key in it
 * is refused, so that none ends in a log or with the AI's model. Services are
 * asked through [net] with the registry's lock let go ([aside]); files on the
 * phone are found and read by [files].
 */
class MapSourceActions(private val maps: OwnMaps, private val aside: Aside, private val net: () -> MapNet, private val files: MapFiles) {
    // The service read last, by the address typed, so that picking a layer of it does not ask for it all again.
    @Volatile private var last: Pair<String, MapService>? = null

    /** Ends the reading of a service nobody waits for any more. */
    fun stop() = net().stop()

    val actions: List<Action> = listOf(
        MapSourceAction(
            LIST, "Basemap sources", "Lists the maps the user added on this phone to show under the layers: each one's id, name, credit, " +
                "highest zoom, whether its key is filled in, and whether it is taken to be in GCJ-02 ($SHIFTED). Tianditu's maps are always there and are not listed",
            Risk.VIEW, """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) {
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("sources") {
                        for (m in maps.list) add(
                            buildJsonObject {
                                put("id", m.id)
                                put("name", m.name)
                                put("credit", m.creditText)
                                put("max_zoom", m.maxZoom)
                                m.provider?.let { put("provider", it) }
                                if (m.keyed) put("has_key", maps.hasKey(m.keyName))
                                if (m.shifted) put("gcj02", true)
                            },
                        )
                    }
                    putJsonObject("providers") { put(MapTiler.ID, buildJsonObject { put("has_key", maps.hasKey(MapTiler.ID)) }) }
                },
            )
        },
        MapSourceAction(
            ADD, "Add basemap source",
            "Adds a map to show under the layers, on this phone only. Either a layer of a WMTS or WMS server: service its address, layer the layer's name " +
                "as $LAYERS lists them, credit only if the server says none; or a file on this phone: file and table as $FILES lists them; or one of a provider's, with the key the user filled in for it: " +
                "provider maptiler, map satellite, hybrid (satellite with names), outdoor, topo or streets; or one by its address, https only: url with {z}, {x} and {y} " +
                "(or {-y}, rows from the south) for a tile's numbers, or {bbox-epsg-3857} in a WMS GetMap address, max_zoom (1 to 22) and " +
                "credit, who the map is by, as its provider wants it written. Put {key} where the address needs a key, never the key: the user types that in the app",
            Risk.SETTINGS,
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"id": {"type": "string"}, "name": {"type": "string"},
                "provider": {"enum": ["maptiler"]}, "service": {"type": "string"}, "layer": {"type": "string"},
                "file": {"type": "string"}, "table": {"type": "string"}, "map": {"enum": ["satellite", "hybrid", "outdoor", "topo", "streets"]},
                "url": {"type": "string"}, "max_zoom": {"type": "integer", "minimum": 1, "maximum": 22}, "credit": {"type": "string"}}}""",
            """{"name": "MapTiler", "provider": "maptiler", "map": "satellite"}""",
            ::add,
        ),
        MapSourceAction(
            FILES, "Offline basemap files",
            "Lists the files of map tiles in the GeoCrew folder that can be shown under the layers where they are: MBTiles, PMTiles, tables of tiles in a GeoPackage, " +
                "and GeoTIFFs, each with its path, its table for a GeoPackage, its name and size in bytes. Add one with $ADD, giving file (and table)",
            Risk.VIEW, """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) {
            val found = aside.aside { files.found() }
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("files") {
                        for (f in found.files) add(
                            buildJsonObject {
                                put("file", f.path)
                                f.table?.let { put("table", it) }
                                put("name", f.name)
                                put("bytes", f.bytes)
                            },
                        )
                    }
                    if (found.more) put("more", true)
                },
            )
        },
        MapSourceAction(
            LAYERS, "Layers of a map service",
            "Reads what a WMTS or WMS server offers and lists its layers: name, title, the groups it stands under, who it is by, and whether it can be shown " +
                "(if not, why: grid, in no coordinate system the app can draw, or format). url is the server's address, https only; put {key} where it needs a key, never the key. " +
                "find keeps the layers whose title, name or groups have those words. Add one with $ADD, service being the same url and layer its name",
            Risk.VIEW,
            """{"type": "object", "additionalProperties": false, "required": ["url"], "properties": {"url": {"type": "string"}, "find": {"type": "string"},
                "limit": {"type": "integer", "minimum": 1, "maximum": ${MapService.MOST_LAYERS}}, "id": {"type": "string"}}}""",
            """{"url": "https://example.org/geoserver/wms", "find": "geology"}""",
            ::layers,
        ),
        MapSourceAction(
            REMOVE, "Remove basemap source", "Takes a map the user added off this phone's list, with its key; projects and their data stay as they are",
            Risk.DELETE, """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string"}}}""", """{"id": "3f0c"}""",
        ) { p ->
            val id = p.text("id")
            if (maps.list.none { it.id == id }) return@MapSourceAction ActionResult.Failed("not_found", "there is no such map")
            maps.remove(id!!)
            ActionResult.Done()
        },
        MapSourceAction(
            SHIFTED, "Basemap in GCJ-02",
            "Says whether a map the user added is one in GCJ-02, the shifted coordinates of Chinese providers, so that points lie some hundred metres beside its roads. While such a map shows, " +
                "the app draws everything else where that map has it. Only the picture changes: what is kept, sent and exported has true coordinates all the same. Never do this for a map that fits already",
            Risk.SETTINGS, """{"type": "object", "additionalProperties": false, "required": ["id", "shifted"], "properties": {"id": {"type": "string"}, "shifted": {"type": "boolean"}}}""",
            """{"id": "3f0c", "shifted": true}""",
        ) { p -> shift(p) },
    )

    private fun shift(p: JsonObject): ActionResult = try {
        if (maps.shift(p.text("id")!!, p.text("shifted") == "true")) ActionResult.Done() else ActionResult.Failed("not_found", "there is no such map")
    } catch (e: IOException) {
        ActionResult.Failed(NOT_KEPT, "the list of maps could not be written")
    }

    private suspend fun add(p: JsonObject): ActionResult {
        val name = p.text("name")?.trim().orEmpty()
        if (name.isEmpty()) return ActionResult.Failed(INCOMPLETE, "name is empty")
        val id = p.text("id") ?: UUID.randomUUID().toString()
        if (id == MapTiler.ID || maps.list.any { it.id == id }) return ActionResult.Failed(TAKEN, "there is a map $id already: leave id out")
        val map = if (p.text("file") != null) {
            try {
                files.map(id, name, p.text("file")!!, p.text("table"))
            } catch (e: TilePack.Unusable) {
                val why = when (e.wrong) {
                    TilePack.Wrong.DAMAGED -> FILE_DAMAGED
                    TilePack.Wrong.NO_TILES -> FILE_NO_TILES
                    TilePack.Wrong.KIND -> FILE_KIND
                    TilePack.Wrong.GRID -> FILE_GRID
                }
                return ActionResult.Failed(why, e.message.orEmpty())
            } catch (e: IOException) {
                return ActionResult.Failed(FILE_GONE, "the file is not there, or cannot be read")
            }
        } else if (p.text("provider") == MapTiler.ID) {
            val style = MapTiler.Style.of(p.text("map")) ?: return ActionResult.Failed(INCOMPLETE, "map says which of MapTiler's maps")
            val key = maps.toTry(MapTiler.ID).firstOrNull() ?: return ActionResult.Failed(NO_KEY, "the user has not filled in a MapTiler key")
            if (!MapTiler.isKey(key)) return ActionResult.Failed(KEY_REFUSED, "that is not a MapTiler key")
            val told = try {
                aside.aside { net().get(MapTiler.about(style, key)) { code, body -> code to String(body.readUpTo(MOST_TOLD), Charsets.UTF_8) } }
            } catch (e: IOException) {
                return ActionResult.Failed(NO_CONNECTION, "MapTiler did not answer")
            }
            if (told.first == 401 || told.first == 403) return ActionResult.Failed(KEY_REFUSED, "MapTiler turned the key down")
            val about = TileJson.read(told.second).takeIf { told.first == 200 } ?: return ActionResult.Failed(NO_ANSWER, "MapTiler answered ${told.first}")
            MapTiler.source(id, name, style, about)
        } else if (p.text("service") != null) {
            val service = when (val read = read(p.text("service")!!, id)) {
                is Read.Is -> read.service
                is Read.Not -> return read.why
            }
            val layer = service.layers.firstOrNull { it.name == p.text("layer") } ?: return ActionResult.Failed("not_found", "the server has no such layer")
            val credit = p.text("credit")?.trim().orEmpty().ifEmpty { layer.credit }
            val made = layer.source(id, name, listOf(Credit(credit))) ?: return ActionResult.Failed(NOT_SHOWN, "the app cannot show this layer: ${layer.why?.name?.lowercase() ?: "its grid makes no sense"}")
            // A server may write a key of its own into its addresses.
            val (url, more) = MapSource.liftKeys(made.url)
            val had = maps.toTry(id)
            if (more.isNotEmpty()) maps.offer(id, had + List((MapSource.keyPlaces(made.url) - had.size).coerceAtLeast(0)) { "" } + more)
            made.copy(url = url)
        } else {
            val url = MapSource.tidy(p.text("url") ?: return ActionResult.Failed(INCOMPLETE, "url or provider is missing"))
            MapSource.problem(url)?.let { return ActionResult.Failed(BAD_ADDRESS, "the address will not do: ${it.name.lowercase()}") }
            if (MapSource.liftKeys(url).second.isNotEmpty()) return ActionResult.Failed(BAD_ADDRESS, "the address has a key in it: put {key} there")
            val credit = p.text("credit")?.trim().orEmpty().ifEmpty { return ActionResult.Failed(INCOMPLETE, "credit is empty") }
            MapSource(id, name, url, (p["max_zoom"] as? JsonPrimitive)?.intOrNull ?: MapSource.USUAL_ZOOM, listOf(Credit(credit)))
        }
        try {
            maps.add(map)
        } catch (e: IOException) {
            return ActionResult.Failed(NOT_KEPT, "the list of maps could not be written")
        }
        return ActionResult.Done(buildJsonObject { put("id", id); if (map.keyed) put("has_key", maps.hasKey(map.keyName)) })
    }

    private sealed interface Read {
        class Is(val service: MapService) : Read
        class Not(val why: ActionResult.Failed) : Read
    }

    /** What the server at [typed] offers, with the keys offered or kept under [id]; or why nothing came of asking. */
    private fun read(typed: String, id: String?): Read {
        val url = MapSource.tidy(typed)
        if (!url.startsWith("https://", ignoreCase = true)) return Read.Not(ActionResult.Failed(NOT_HTTPS, "the address begins with https://"))
        if (MapSource.liftKeys(url).second.isNotEmpty()) return Read.Not(ActionResult.Failed(BAD_ADDRESS, "the address has a key in it: put {key} there"))
        val keys = id?.let(maps::toTry).orEmpty()
        val asked = url + " " + keys.hashCode()
        last?.let { (of, service) -> if (of == asked) return Read.Is(service) }
        // The first that says something of itself decides what is said when none is a service.
        var why: ActionResult.Failed? = null
        for (address in MapService.addresses(url)) {
            val service = try {
                aside.aside {
                    net().get(MapSource.fill(address, keys)) { code, body ->
                        if (code == 401 || code == 403) throw Answered(KEY_REFUSED)
                        if (code >= 500) throw Answered(NO_ANSWER)
                        if (code !in 200..299) throw Answered(NOT_A_SERVICE)
                        MapService.read(body, address, keys)
                    }
                }
            } catch (e: Answered) {
                why = why?.takeIf { it.code != NOT_A_SERVICE } ?: ActionResult.Failed(e.why, "the server said no")
                continue
            } catch (e: MapService.Unreadable) {
                why = why?.takeIf { it.code != NOT_A_SERVICE } ?: ActionResult.Failed(
                    when (e.wrong) {
                        MapService.Wrong.NOT_A_SERVICE -> NOT_A_SERVICE
                        MapService.Wrong.REFUSED -> REFUSED
                        MapService.Wrong.BROKEN -> BROKEN
                        MapService.Wrong.EMPTY -> EMPTY
                    },
                    e.message.orEmpty(),
                )
                continue
            } catch (e: MapService.TooMuch) {
                return Read.Not(ActionResult.Failed(BROKEN, "the server's description makes no sense"))
            } catch (e: IOException) {
                return Read.Not(ActionResult.Failed(NO_CONNECTION, "the server did not answer, or not to the end"))
            }
            last = asked to service
            return Read.Is(service)
        }
        return Read.Not(why ?: ActionResult.Failed(NOT_A_SERVICE, "there is no map service there"))
    }

    private class Answered(val why: String) : IOException(why)

    private fun layers(p: JsonObject): ActionResult {
        val service = when (val read = read(p.text("url")!!, p.text("id"))) {
            is Read.Is -> read.service
            is Read.Not -> return read.why
        }
        val words = p.text("find").orEmpty().trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val found = service.layers.filter { l -> words.all { w -> l.title.contains(w, ignoreCase = true) || l.name.contains(w, ignoreCase = true) || l.groups.any { it.contains(w, ignoreCase = true) } } }
        val limit = (p["limit"] as? JsonPrimitive)?.intOrNull ?: USUAL_LIMIT
        return ActionResult.Done(
            buildJsonObject {
                put("title", service.title)
                putJsonArray("layers") {
                    for (l in found.take(limit)) add(
                        buildJsonObject {
                            put("name", l.name)
                            put("title", l.title)
                            if (l.groups.isNotEmpty()) putJsonArray("groups") { l.groups.forEach { add(it) } }
                            put("credit", l.credit)
                            put("shown", l.why == null)
                            l.why?.let { why ->
                                put("why", why.name.lowercase())
                                putJsonArray("crs") { l.crs.forEach { add(it) } }
                            }
                        },
                    )
                }
                put("found", found.size)
                if (service.more) put("more", true)
            },
        )
    }

    private class MapSourceAction(
        id: String, name: String, description: String, risk: Risk, params: String, example: String, private val body: suspend (JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(
            id, name, description, Json.parseToJsonElement(params).jsonObject, risk, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val LIST = "basemap.source.list"
        const val ADD = "basemap.source.add"
        const val LAYERS = "basemap.service.layers"
        const val FILES = "basemap.file.list"
        const val REMOVE = "basemap.source.remove"
        const val SHIFTED = "basemap.source.shifted"

        const val INCOMPLETE = "incomplete"
        const val TAKEN = "taken"
        const val BAD_ADDRESS = "bad_address"
        const val NO_KEY = "no_key"
        const val KEY_REFUSED = "key_refused"
        const val NO_CONNECTION = "no_connection"
        const val NO_ANSWER = "no_answer"
        const val NOT_KEPT = "not_kept"
        const val NOT_HTTPS = "not_https"
        const val NOT_A_SERVICE = "not_a_service"
        const val REFUSED = "refused"
        const val BROKEN = "broken"
        const val EMPTY = "no_layers"
        const val NOT_SHOWN = "not_shown"

        const val FILE_DAMAGED = "file_damaged"
        const val FILE_NO_TILES = "file_no_tiles"
        const val FILE_KIND = "file_kind"
        const val FILE_GRID = "file_grid"
        const val FILE_GONE = "file_gone"

        private const val USUAL_LIMIT = 100

        // The most read of what a provider says of one map, in bytes.
        private const val MOST_TOLD = 1024 * 1024

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/** Adds [map], typed by the user with [keys]: the map through its action, the keys beside it. */
internal suspend fun AppGraph.addMap(map: MapSource, keys: List<String>): Outcome {
    if (keys.isNotEmpty()) ownMaps.offer(map.keyName, keys)
    val added = invoke(
        MapSourceActions.ADD,
        buildJsonObject { put("id", map.id); put("name", map.name); put("url", map.url); put("max_zoom", map.maxZoom); put("credit", map.creditText) },
    )
    if (added !is Outcome.Done) ownMaps.withdraw(map.keyName)
    return added
}
