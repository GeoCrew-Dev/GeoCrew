package org.geocrew.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.files.FileActions
import org.geocrew.core.project.sample.FirstStep
import org.geocrew.core.project.sample.SampleData
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.storage.AttachmentActions
import org.geocrew.storage.ImportActions
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Workspace

/**
 * The sample project and the list of first things to try on it: which project it is, and what was tried, kept on this
 * phone. The list ticks itself as the user does each on the sample ([saw]), and can be ticked by hand.
 */
class FirstSteps(context: Context) {
    private val prefs = context.getSharedPreferences("geocrew-first-steps", Context.MODE_PRIVATE)

    /** The sample project's name, while there is one. */
    var project by mutableStateOf(prefs.getString(PROJECT, null))
        private set

    // It is known by its id, whatever the user names it.
    private var id = prefs.getString(ID, null)
    var done by mutableStateOf(prefs.getStringSet(DONE, null).orEmpty().mapNotNullTo(HashSet<FirstStep>()) { n -> FirstStep.entries.firstOrNull { it.name == n } }.toSet())
        private set

    /** The list comes up by itself the first time the sample opens. */
    var shownOnce by mutableStateOf(prefs.getBoolean(SHOWN, false))
        private set

    fun tick(step: FirstStep, on: Boolean = true) {
        val now = if (on) done + step else done - step
        if (now == done) return
        done = now
        prefs.edit().putStringSet(DONE, now.mapTo(HashSet()) { it.name }).apply()
    }

    /** The user did [action] in the project of id [open]: a step of the list, when it is the sample. */
    fun saw(open: String?, action: String, params: JsonObject) {
        if (open == null || open != id) return
        FirstStep.of(action, params).forEach(::tick)
    }

    fun shown() {
        shownOnce = true
        prefs.edit().putBoolean(SHOWN, true).apply()
    }

    /**
     * The projects there are now, by [names], with [idOf] each: the sample may have been renamed, or deleted as any
     * project is, among the files. Then another can be made.
     */
    internal fun look(names: List<String>, idOf: (String) -> String?) {
        val now = FirstStep.sampleAmong(names, project ?: return, id ?: return, idOf)
        if (now == project) return
        project = now
        if (now == null) id = null
        prefs.edit().putString(PROJECT, now).putString(ID, id).apply()
    }

    // One sample is made at a time, also when the page that asked for it has gone.
    internal val oneAtATime = Mutex()

    // The name of the sample being made, kept until it is whole: one left by the app's end in the middle goes ([tidySample]).
    internal var making: String?
        get() = prefs.getString(MAKING, null)
        set(name) = prefs.edit().putString(MAKING, name).commit().let {}

    /** [name] is the sample now, with nothing tried on it yet. */
    internal fun begin(name: String, id: String?) {
        project = name
        this.id = id
        done = emptySet()
        shownOnce = false
        prefs.edit().putString(PROJECT, name).putString(ID, id).remove(DONE).remove(SHOWN).remove(MAKING).apply()
    }

    internal fun end() {
        project = null
        id = null
        prefs.edit().remove(PROJECT).remove(ID).apply()
    }

    private companion object {
        const val PROJECT = "project"
        const val ID = "id"
        const val DONE = "done"
        const val SHOWN = "shown"
        const val MAKING = "making"
    }
}

/**
 * A sample half made when the app was ended goes, before the home screen lists it: once listed the user may open it and
 * put things in it, so it is given one try, the first time the projects are looked at, and never deleted later.
 */
suspend fun tidySample(graph: AppGraph) {
    val steps = graph.firstSteps
    if (!steps.oneAtATime.tryLock()) return
    try {
        val left = steps.making ?: return
        steps.making = null
        removeProject(graph, left)
    } finally {
        steps.oneAtATime.unlock()
    }
}

/** Makes the sample project and closes it; Done gives its name, anything else is what went wrong, and nothing is left of it. */
suspend fun makeSample(graph: AppGraph, context: Context): Outcome {
    tidySample(graph)
    return graph.firstSteps.oneAtATime.withLock { graph.firstSteps.project?.let { Outcome.Done(JsonPrimitive(it)) } ?: make(graph, context) }
}

private suspend fun make(graph: AppGraph, context: Context): Outcome {
    if (withContext(Dispatchers.IO) { graph.root.usableSpace.let { it in 1 until SAMPLE_ROOM } }) return Outcome.Failed(NO_ROOM, "too little space for the sample")
    val language = AppLanguage.speaking(context)
    val data = SampleData(language == "zh")
    val listed = graph.invoke(Workspace.LIST)
    if (listed !is Outcome.Done) return listed
    val taken = ((listed.output as? JsonObject)?.get("projects") as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull?.lowercase() }
    val name = generateSequence(1) { it + 1 }.map { if (it == 1) data.project else "${data.project} $it" }.first { it.lowercase() !in taken && !File(graph.root, it).exists() }
    val scratch = File(context.cacheDir, "sample").apply { deleteRecursively(); mkdirs() }
    graph.firstSteps.making = name
    return withContext(NonCancellable) {
        val made = runCatching { fill(graph, data, name, language, scratch) }.getOrElse { Outcome.Failed("failed", it.toString()) }
        scratch.deleteRecursively()
        if (made is Outcome.Done) {
            graph.firstSteps.begin(name, withContext(Dispatchers.IO) { graph.projectId(name) })
        } else {
            graph.invoke(Editing.DISCARD_ALL)
            graph.invoke(Workspace.CLOSE)
            removeProject(graph, name)
            graph.firstSteps.making = null
        }
        made
    }
}

/** Takes the sample off the phone, closed already. What went wrong, or Done. */
suspend fun removeSample(graph: AppGraph): Outcome {
    val name = graph.firstSteps.project ?: return Outcome.Done(JsonObject(emptyMap()))
    val gone = removeProject(graph, name)
    if (gone is Outcome.Done) graph.firstSteps.end()
    return gone
}

private suspend fun removeProject(graph: AppGraph, name: String): Outcome {
    val folder = File(graph.root, name)
    if (!withContext(Dispatchers.IO) { folder.exists() }) return Outcome.Done(JsonObject(emptyMap()))
    val gone = graph.invoke(FileActions.DELETE, buildJsonObject { put("path", folder.path) })
    if (gone is Outcome.Done) withContext(Dispatchers.IO) { graph.thumbnail(name).delete() }
    return gone
}

/** There is too little space on the phone for the sample. */
internal const val NO_ROOM = "sample_no_space"

// What the sample takes while it is made, several times over.
private const val SAMPLE_ROOM = 50L * 1024 * 1024

private class Stopped(val outcome: Outcome) : Exception(outcome.toString())

private suspend fun fill(graph: AppGraph, data: SampleData, name: String, language: String, scratch: File): Outcome {
    suspend fun act(action: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
        val done = graph.invoke(action, params)
        if (done !is Outcome.Done) throw Stopped(done)
        return done.output as? JsonObject ?: JsonObject(emptyMap())
    }
    try {
        act(Workspace.CREATE, buildJsonObject { put("name", name); put("language", language) })
        // In the project's own folder: it goes where the project goes, and with it.
        val heights = File(File(graph.root, name), "DEM.tif")
        withContext(Dispatchers.IO) {
            File(scratch, "heights.raw").writeBytes(SampleData.heights())
            val vrt = File(scratch, "heights.vrt").apply { writeText(SampleData.heightsVrt("heights.raw")) }
            GeoCrewNative.run(arrayOf("raster", "convert", "--of", "GTiff", "--co", "COMPRESS=DEFLATE", vrt.path, heights.path))
        }
        act(RasterActions.ADD, buildJsonObject { put("path", heights.path); put("name", "DEM") })
        act(RasterActions.DISPLAY, buildJsonObject { put("name", "DEM"); put("render", "hillshade") })
        // The last brought in is drawn over the others.
        for (layer in listOf(data.units, data.lines, data.springs, data.outcrops)) {
            val file = File(scratch, "${layer.name}.geojson")
            withContext(Dispatchers.IO) { file.writeText(layer.geoJson.toString()) }
            act(ImportActions.IMPORT, buildJsonObject { put("path", file.path) })
        }
        fun style(layer: SampleData.Layer, make: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject { put("layer", layer.name); putJsonObject("style", make) }
        act(Workspace.LAYER_STYLE, style(data.units) {
            put("field", data.rock)
            put("fill", 0.35)
            putJsonArray("classes") {
                for ((rock, colour) in data.rocks.zip(listOf("#e57373", "#ffb74d", "#4fc3f7"))) add(buildJsonObject { put("value", rock); put("color", colour) })
            }
        })
        act(Workspace.LAYER_STYLE, style(data.springs) { put("color", "#1565c0"); put("size", 8); put("label", data.name) })
        act(Workspace.LAYER_STYLE, style(data.outcrops) { put("color", "#fdd835"); put("size", 7); put("label", data.name); put("attitude", true) })
        photos(data, scratch, ::act)
        act(Workspace.CLOSE)
        return Outcome.Done(JsonPrimitive(name))
    } catch (e: Stopped) {
        return e.outcome
    }
}

// Pictures drawn here, one on each of the first outcrops of the three rocks.
private suspend fun photos(data: SampleData, scratch: File, act: suspend (String, JsonObject) -> JsonObject) {
    val layer = data.outcrops.name
    val rows = (act(Workspace.FEATURES, buildJsonObject { put("layer", layer) })["features"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    act(Editing.START, buildJsonObject { put("layer", layer) })
    for ((i, rock) in data.rocks.withIndex()) {
        val row = rows.firstOrNull { ((it["properties"] as? JsonObject)?.get(data.rock) as? JsonPrimitive)?.contentOrNull == rock } ?: continue
        val fid = (row["id"] as? JsonPrimitive)?.longOrNull ?: continue
        val file = File(scratch, SampleData.picture(rock))
        withContext(Dispatchers.Default) { drawn(i).let { b -> file.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }; b.recycle() } }
        val stored = act(AttachmentActions.IMPORT, buildJsonObject { put("path", file.path) })
        act(
            Editing.ATTACHMENTS,
            buildJsonObject {
                put("layer", layer)
                put("fid", fid)
                put("attachments", buildJsonArray { add(JsonObject(stored.filterKeys { it in setOf("file", "thumb", "type", "size", "name") })) })
            },
        )
    }
    act(Editing.SAVE, buildJsonObject { put("layer", layer) })
}

// An outcrop as a child would draw it: sky, beds that dip to the right, and grass; each rock in colours of its own.
private fun drawn(rock: Int): Bitmap {
    val (width, height) = 1200 to 900
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    canvas.drawColor(Color.rgb(176, 214, 238))
    val beds = listOf(
        listOf(Color.rgb(196, 158, 152), Color.rgb(182, 140, 136)),
        listOf(Color.rgb(214, 170, 110), Color.rgb(188, 142, 84), Color.rgb(224, 190, 138)),
        listOf(Color.rgb(166, 172, 176), Color.rgb(142, 150, 156), Color.rgb(186, 190, 192)),
    )[rock]
    val face = Path().apply {
        moveTo(0f, 330f); lineTo(260f, 210f); lineTo(620f, 170f); lineTo(900f, 260f); lineTo(1200f, 230f); lineTo(1200f, 900f); lineTo(0f, 900f); close()
    }
    canvas.save()
    canvas.clipPath(face)
    for (i in -8..24) {
        paint.color = beds[Math.floorMod(i, beds.size)]
        val y = i * 62f
        canvas.drawPath(Path().apply { moveTo(-20f, y); lineTo(1220f, y + 460f); lineTo(1220f, y + 530f); lineTo(-20f, y + 70f); close() }, paint)
    }
    // Joints across the beds.
    paint.color = Color.argb(120, 60, 50, 45)
    paint.strokeWidth = 5f
    for (i in 0..7) canvas.drawLine(120f + i * 150f, 160f, 40f + i * 150f, 900f, paint)
    canvas.restore()
    paint.color = Color.rgb(104, 148, 84)
    canvas.drawPath(Path().apply { moveTo(0f, 780f); quadTo(400f, 700f, 760f, 790f); quadTo(1000f, 840f, 1200f, 770f); lineTo(1200f, 900f); lineTo(0f, 900f); close() }, paint)
    return bitmap
}
