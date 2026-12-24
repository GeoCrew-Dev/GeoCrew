package org.geocrew.android.speed

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.android.AppGraph
import org.geocrew.android.GeoCrewApplication
import org.geocrew.android.MainActivity
import org.geocrew.android.walk.Phone
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.ImportActions
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

/**
 * How fast the app is on a project of a hundred thousand points, against docs/budgets.md: opening it, moving its map, changing
 * one point, and the memory it takes. Run by scripts/speed.sh, on the emulator or on a phone, and only by it ("speed" is
 * given): the numbers go to the log, from which the script makes a table. What it measures is the app as it is, on the
 * clock on the wall: no test rule holds its coroutines or animations. It deletes nothing but the project it makes.
 */
@RunWith(AndroidJUnit4::class)
class SpeedTest {
    private val arguments = InstrumentationRegistry.getArguments()
    private val graph: AppGraph get() = (Phone.context.applicationContext as GeoCrewApplication).graph

    private fun say(what: String, value: Long, unit: String) = Log.i(TAG, "$what=$value $unit").let { }

    private fun act(action: String, params: String): JsonElement {
        val done = runBlocking { graph.invoke(action, Json.parseToJsonElement(params).jsonObject) }
        check(done is Outcome.Done) { "$action: $done" }
        return done.output
    }

    @Test
    fun aHundredThousandPoints() {
        assumeTrue("run by scripts/speed.sh", arguments.getString("speed") == "true")
        Phone.grantAll()
        graph.root.mkdirs()
        remove()
        try {
            make()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // The first small one is for the app to have been through its pages once, as it has on any day but the first.
                open(scenario, SMALL)
                Phone.automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                waitFor("home", 30) { node(PROJECT) != null }
                say("memory at home", pss(), "MB")
                val opened = open(scenario, PROJECT)
                say("open small", small, "ms")
                say("open: the map is there", opened.first, "ms")
                say("open: all points drawn", opened.second, "ms")
                say("open: longest freeze", freeze.get(), "ms")
                say("memory with it open", pss(), "MB")
                say("java heap with it open", heap(), "MB")
                drag(scenario, "whole")
                closer(scenario)
                drag(scenario, "close")
                say("memory after moving about", pss(), "MB")
                change(scenario)
                assertTrue("it took ${opened.second} ms to open", opened.second < MOST_OPEN_MS)
                assertTrue("${heap()} MB of Java heap", heap() < MOST_HEAP_MB)
            }
        } finally {
            remove()
        }
    }

    // Both projects, closed: they are on cards at home.
    private fun make() {
        val imports = File(graph.root, Projects.IMPORTS).apply { mkdirs() }
        for ((name, count) in listOf(SMALL to 30, PROJECT to MANY)) {
            act(Workspace.CREATE, """{"name": "$name", "language": "zh"}""")
            val file = File(imports, "$LAYER.geojson")
            file.bufferedWriter().use { out ->
                out.write("{\"type\":\"FeatureCollection\",\"features\":[")
                for (i in 0 until count) {
                    if (i > 0) out.write(",\n")
                    val (row, column) = i / 400 to i % 400
                    out.write(
                        """{"type":"Feature","geometry":{"type":"Point","coordinates":[${108.7 + column * 0.0005 + 0.0001 * sin(i * 1.3)},${34.0 + row * 0.0005 + 0.0001 * sin(i * 0.7)}]},""" +
                            """"properties":{"点名":"S${100000 + i}","岩性":"${ROCKS[i % 5]}","倾向":${i * 37 % 360},"倾角":${i * 11 % 90},"铜":${i % 997 / 10.0},"描述":${if (i % 3 == 0) "\"层理清楚，节理两组\"" else "null"},"时间":"2026-12-24T08:${10 + i % 50}:00"}}""",
                    )
                }
                out.write("]}")
            }
            val from = SystemClock.elapsedRealtime()
            act(ImportActions.IMPORT, """{"path": "${file.path}"}""")
            if (count == MANY) say("import", SystemClock.elapsedRealtime() - from, "ms")
            file.delete()
            act(Workspace.LAYER_STYLE, """{"layer": "$LAYER", "style": {"color": "#e53935", "size": 5, "label": "点名"}}""")
            act(Workspace.CLOSE, "{}")
        }
    }

    private fun remove() {
        runBlocking {
            graph.invoke(Editing.DISCARD_ALL, Json.parseToJsonElement("{}").jsonObject)
            graph.invoke(Workspace.CLOSE, Json.parseToJsonElement("{}").jsonObject)
        }
        for (name in listOf(SMALL, PROJECT)) File(graph.root, name).deleteRecursively()
    }

    private var small = 0L
    private val freeze = AtomicLong()

    // Taps [name]'s card at home, and waits for its map, then for its points to be drawn; how long each took, from the tap.
    private fun open(scenario: ActivityScenario<MainActivity>, name: String): Pair<Long, Long> {
        waitFor("the card of $name", 60) { node(name) != null }
        Thread.sleep(1_000)
        val watch = Freezes().also { it.start() }
        val from = SystemClock.elapsedRealtime()
        val card = checkNotNull(node(name))
        generateSequence(card) { it.parent }.first { it.isClickable }.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        waitFor("the map", 60) { mapView(scenario) != null }
        val there = SystemClock.elapsedRealtime() - from
        val view = checkNotNull(mapView(scenario))
        // It goes to the project's points once it has them, from all of China; then it is at rest when all are drawn.
        waitFor("the points of $name", 240) { (onMap(scenario, view) { it.cameraPosition.zoom } ?: 0.0) > 6 }
        idle(scenario, view)
        val drawn = SystemClock.elapsedRealtime() - from
        freeze.set(watch.stop())
        if (name == SMALL) small = drawn
        return there to drawn
    }

    private fun idle(scenario: ActivityScenario<MainActivity>, view: MapView) {
        val idle = CountDownLatch(1)
        val listener = MapView.OnDidBecomeIdleListener { idle.countDown() }
        onMap(scenario, view) { view.addOnDidBecomeIdleListener(listener); it.triggerRepaint() }
        check(idle.await(120, TimeUnit.SECONDS)) { "the map did not come to rest" }
        onMap(scenario, view) { view.removeOnDidBecomeIdleListener(listener) }
    }

    // A finger drags the map to and fro for a few seconds; how many frames the map drew in each.
    private fun drag(scenario: ActivityScenario<MainActivity>, how: String) {
        val view = checkNotNull(mapView(scenario))
        val frames = AtomicInteger()
        val count = MapView.OnDidFinishRenderingFrameListener { _, _, _ -> frames.incrementAndGet() }
        val (cx, cy) = IntArray(2).also { at -> scenario.onActivity { view.getLocationOnScreen(at) } }.let { it[0] + view.width / 2f to it[1] + view.height / 2f }
        scenario.onActivity { view.addOnDidFinishRenderingFrameListener(count) }
        val watch = Freezes().also { it.start() }
        val from = SystemClock.elapsedRealtime()
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, t: Long) {
            val x = cx + view.width * 0.3f * sin(t / 1000.0 * Math.PI).toFloat()
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, cy, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            Phone.automation.injectInputEvent(event, false)
            event.recycle()
        }
        touch(MotionEvent.ACTION_DOWN, 0)
        while (SystemClock.elapsedRealtime() - from < DRAG_MS) {
            touch(MotionEvent.ACTION_MOVE, SystemClock.elapsedRealtime() - from)
            Thread.sleep(8)
        }
        touch(MotionEvent.ACTION_UP, SystemClock.elapsedRealtime() - from)
        val took = SystemClock.elapsedRealtime() - from
        scenario.onActivity { view.removeOnDidFinishRenderingFrameListener(count) }
        say("dragging, $how: frames a second", frames.get() * 1000L / took, "fps")
        say("dragging, $how: longest freeze", watch.stop(), "ms")
        idle(scenario, view)
    }

    private fun closer(scenario: ActivityScenario<MainActivity>) {
        val view = checkNotNull(mapView(scenario))
        onMap(scenario, view) { it.cameraPosition = org.maplibre.android.camera.CameraPosition.Builder().target(it.cameraPosition.target).zoom(15.0).build() }
        idle(scenario, view)
    }

    // One point given another value, as its form does it, and the layer read again for the map after.
    private fun change(scenario: ActivityScenario<MainActivity>) {
        checkNotNull(mapView(scenario))
        act(Editing.START, """{"layer": "$LAYER"}""")
        val read = act(Workspace.FEATURES, """{"layer": "$LAYER", "srs": "EPSG:4490", "filtered": true}""").jsonObject.getValue("features").jsonArray
        val fid = read[MANY / 2].jsonObject.getValue("id").jsonPrimitive.content
        val from = SystemClock.elapsedRealtime()
        act(Editing.VALUES, """{"layer": "$LAYER", "fid": $fid, "values": {"岩性": "花岗岩"}}""")
        act(Workspace.FEATURES, """{"layer": "$LAYER", "srs": "EPSG:4490", "filtered": true}""")
        say("one point changed and read again", SystemClock.elapsedRealtime() - from, "ms")
        val save = SystemClock.elapsedRealtime()
        act(Editing.SAVE_ALL, "{}")
        act(Workspace.FEATURES, """{"layer": "$LAYER", "srs": "EPSG:4490", "filtered": true}""")
        say("saved and read again", SystemClock.elapsedRealtime() - save, "ms")
    }

    private fun pss(): Long = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss / 1024L

    private fun heap(): Long {
        repeat(3) { Runtime.getRuntime().gc(); Thread.sleep(100) }
        return Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() } / 1024 / 1024
    }

    private fun node(text: String): AccessibilityNodeInfo? =
        Phone.automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull()

    private fun waitFor(what: String, seconds: Int, there: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1000L
        while (!there()) {
            check(SystemClock.elapsedRealtime() < end) { "$what did not come" }
            Thread.sleep(20)
        }
    }

    private fun mapView(scenario: ActivityScenario<MainActivity>): MapView? {
        fun find(v: View): MapView? = v as? MapView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        var found: MapView? = null
        scenario.onActivity { found = find(it.window.decorView) }
        return found
    }

    private fun <T> onMap(scenario: ActivityScenario<MainActivity>, view: MapView, block: (MapLibreMap) -> T): T? {
        val done = CountDownLatch(1)
        var result: T? = null
        scenario.onActivity { view.getMapAsync { result = block(it); done.countDown() } }
        done.await(60, TimeUnit.SECONDS)
        return result
    }

    // How long the main thread at most took to come round to something small: for so long the app answers no finger.
    private class Freezes {
        private val main = Handler(Looper.getMainLooper())
        private val longest = AtomicLong()
        @Volatile private var going = true
        private var last = 0L

        private val tick = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                longest.accumulateAndGet(now - last - EVERY, ::maxOf)
                last = now
                if (going) main.postDelayed(this, EVERY)
            }
        }

        fun start() = main.post { last = SystemClock.uptimeMillis(); main.postDelayed(tick, EVERY) }

        fun stop(): Long {
            going = false
            return longest.get()
        }
    }

    private companion object {
        const val TAG = "GeoCrewSpeed"
        const val PROJECT = "十万个点"
        const val SMALL = "三十个点"
        const val LAYER = "采样点"
        const val MANY = 100_000
        const val DRAG_MS = 6_000L
        const val EVERY = 10L

        // Far more than it should be, as CI's emulator is slow and never the same twice: past this something is wrong.
        const val MOST_OPEN_MS = 90_000L
        const val MOST_HEAP_MB = 260L
        val ROCKS = listOf("花岗岩", "片麻岩", "灰岩", "砂岩", "页岩")
    }
}
