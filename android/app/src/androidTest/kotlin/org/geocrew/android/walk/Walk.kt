package org.geocrew.android.walk

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import org.geocrew.android.AppGraph
import org.geocrew.android.GeoCrewApplication
import org.geocrew.android.LayerKind
import org.geocrew.android.MainActivity
import org.geocrew.android.MapTool
import org.geocrew.android.R
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.Workspace
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

/**
 * A walk through the app as a user takes it: from the page it opens on, by the words on the screen, with a picture
 * ([shot]) at each step. Every test of a subclass is walked once in each [Look], from an app with every permission and
 * no project. What is not where the user would look for it, or lies under the keyboard, fails the walk; a picture of
 * how the screen was then is kept too (FAILED).
 */
@RunWith(Parameterized::class)
abstract class Walk {
    @Parameterized.Parameter
    lateinit var look: Look

    // The rule of the second kind: the app's coroutines go on on its main thread, as on a phone (MapLibre insists).
    private val compose = createEmptyComposeRule()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var folder = ""
    private var shots = 0
    private val notes = ArrayList<String>()

    // What the walk did so far, for the log when it fails.
    private val steps = ArrayList<String>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(Prepared()).around(compose).around(Watched())

    /** Whether the walk begins on the permission page; every other begins with all of them given. */
    protected open val withoutPermissions get() = false

    protected val graph: AppGraph get() = (Phone.context.applicationContext as GeoCrewApplication).graph

    /** The GeoCrew folder on the phone: the projects, and what is imported and exported. */
    val projects: File get() = graph.root

    /** A team's server for this run (http://10.0.2.2:…), which lets a new workspace be made; walks that need one are left out without it. */
    val server: String get() = InstrumentationRegistry.getArguments().getString("geocrewServer").orEmpty().also { assumeTrue("no geocrewServer given", it.isNotEmpty()) }

    // ---- The app ----

    /** Starts the app, on the page it opens on. */
    fun open() {
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        settle()
    }

    /** Starts the app and opens project [name] from its card at home, as far as its map. */
    fun open(name: String) {
        if (scenario == null) open()
        tap(name)
        see(R.string.map_menu)
        // Its features are read after the map is there, which then goes to them from all of China; an empty project's stays.
        val end = System.nanoTime() + MAP_PATIENCE_MS * 1_000_000
        while (onMap { _, map -> map.cameraPosition.zoom } < 5 && System.nanoTime() < end) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(50)
        }
        mapSettled()
    }

    /** The app leaves the screen and comes back, as after a look at the system's settings. */
    fun reopen() {
        checkNotNull(scenario) { "open() comes first" }.moveToState(Lifecycle.State.STARTED).moveToState(Lifecycle.State.RESUMED)
        settle()
    }

    fun <T> onActivity(block: (MainActivity) -> T): T {
        var result: Result<T>? = null
        checkNotNull(scenario) { "open() comes first" }.onActivity { result = runCatching { block(it) } }
        return result!!.getOrThrow()
    }

    /** Runs action [action] as the user, to have something to look at before a walk; it must be done. Its output. */
    fun act(action: String, params: String = "{}"): JsonElement {
        val done = runBlocking { graph.invoke(action, Json.parseToJsonElement(params).jsonObject) }
        check(done is Outcome.Done) { "$action: $done" }
        return done.output
    }

    // ---- Words ----

    fun words(@StringRes id: Int, vararg args: Any): String = onActivity { it.getString(id, *args) }

    /** The words for [n] of something, from a plural. */
    fun counted(@PluralsRes id: Int, n: Int, vararg args: Any = arrayOf(n)): String = onActivity { it.resources.getQuantityString(id, n, *args) }

    // ---- What the user does ----

    /**
     * Taps what says [text] (a button's words, or its icon's name for screen readers), scrolling to it if it must.
     * When several do, [beside] says next to which other words (the menu of one layer among many), [nth] which one, from 0.
     */
    fun tap(text: String, beside: String? = null, nth: Int? = null, once: Boolean = false) {
        val (node, scrolled) = reached(text, beside, nth)
        steps += "tap $text" + (beside?.let { " beside $it" } ?: "") + node.fetchSemanticsNode().boundsInWindow.let { " (%.0f,%.0f)".format(it.center.x, it.center.y) }
        // A button may wait for something (the camera to come on, a field to be filled in).
        until("\"$text\" to be tapped: it is greyed out") { SemanticsProperties.Disabled !in node.fetchSemanticsNode().config }
        val before = if (scrolled && !once) said() else null
        // A second tap on a switch turns it back: it is given longer to show the first, as it may be kept in a file before.
        val turns = node.fetchSemanticsNode().config.let { SemanticsProperties.ToggleableState in it || SemanticsProperties.Selected in it }
        node.performClick()
        settle()
        // A tap on a list just scrolled may only stop it, as on a phone, where the user taps again: so when nothing came of it.
        if (before == null) return
        repeat(if (turns) 60 else 10) {
            if (said() != before) return
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(30)
        }
        steps += "tap $text again"
        reach(text, beside, nth).performClick()
        settle()
    }

    fun tap(@StringRes id: Int, beside: String? = null, nth: Int? = null, once: Boolean = false) = tap(words(id), beside, nth, once)

    /** Holds a finger on what says [text]. */
    fun hold(text: String, beside: String? = null, nth: Int? = null) {
        reach(text, beside, nth).performTouchInput { longClick() }
        settle()
    }

    /** Taps the field labelled [label], and types [text] in place of what it has; the keyboard stays up. */
    fun type(label: String, text: String, nth: Int? = null) {
        steps += "type $text into $label"
        val field = reach(label, null, nth, only = hasSetTextAction())
        field.performClick()
        until("the keyboard") { Phone.keyboard() != null }
        // With the keyboard up, the field may have moved.
        reach(label, null, nth, only = hasSetTextAction()).performTextReplacement(text)
        settle()
    }

    fun type(@StringRes label: Int, text: String, nth: Int? = null) = type(words(label), text, nth)

    /** Taps the picture tagged [tag] (a figure drawn by the app) [x] and [y] of its width from its upper left corner, scrolling to it if it must. */
    fun tapPicture(tag: String, x: Double, y: Double) {
        steps += "tap $tag at $x, $y"
        until("the $tag to tap") { nodes(hasTestTag(tag)).any(::inFront) }
        val node = compose.onNode(hasTestTag(tag))
        runCatching { node.performScrollTo() }
        settle()
        node.performTouchInput { click(Offset((width * x).toFloat(), (width * y).toFloat())) }
        settle()
    }

    /** The first words on the screen that [pattern] fits whole: for those with a number in them that the walk does not work out itself. */
    fun said(pattern: Regex): String {
        var found: String? = null
        until("words like $pattern") {
            found = nodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), unmerged = true).filter(::inFront)
                .flatMap { it.config[SemanticsProperties.Text] }.map { it.text }.firstOrNull(pattern::matches)
            found != null
        }
        return found!!
    }

    /** The phone's back: puts the keyboard down when it is up, else what the app makes of it. */
    fun back() {
        val keyboard = Phone.keyboard() != null
        Phone.automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        if (keyboard) until("the keyboard gone") { Phone.keyboard() == null } else Thread.sleep(300)
        settle()
    }

    /** Puts the keyboard down if it is up. */
    fun hideKeyboard() {
        if (Phone.keyboard() != null) back()
    }

    /** A tap on the map at a place. */
    fun tapMap(longitude: Double, latitude: Double) {
        mapSettled()
        val at = onScreen(longitude, latitude)
        nodes(hasClickAction()).filter { inFront(it) && Rect(it.positionOnScreen, it.size.toSize()).contains(Offset(at.x, at.y)) }.minByOrNull { it.size.width * it.size.height }?.let {
            throw AssertionError("$longitude, $latitude lies under ${it.config.getOrNull(SemanticsProperties.ContentDescription) ?: it.config.getOrNull(SemanticsProperties.Text)}: tap another place on the map")
        }
        Phone.touch(at.x, at.y)
        // MapLibre waits to see whether it is the first of two.
        Thread.sleep(500)
        settle()
    }

    // Where on the screen the map shows a place.
    /** Taps the corners of a ring as big as the map has room for: under what says [hint], over the button [button]. */
    fun ringOnMap(@StringRes hint: Int, @StringRes button: Int) {
        mapSettled()
        fun box(id: Int) = nodes(says(words(id)), unmerged = true).filter(::inFront).first().let { Rect(it.positionOnScreen, it.size.toSize()) }
        val gap = onActivity { 16 * it.resources.displayMetrics.density }
        // The buttons of the panel itself may reach lower than its words.
        val panel = nodes(hasClickAction()).filter(::inFront).map { Rect(it.positionOnScreen, it.size.toSize()) }
        val map = onMap { view, _ -> IntArray(2).also(view::getLocationOnScreen).let { Rect(it[0].toFloat(), it[1].toFloat(), it[0].toFloat() + view.width, it[1].toFloat() + view.height) } }
        val top = maxOf(box(hint).bottom, box(R.string.measure_undo).bottom) + gap
        val bottom = box(button).top - gap
        val (left, right) = map.left + map.width * 0.25f to map.left + map.width * 0.75f
        check(bottom - top > 4 * gap) { "no room for a ring between $top and $bottom" }
        for ((x, y) in listOf(left to top, right to top, right to bottom, left to bottom)) {
            check(panel.none { Offset(x, y) in it }) { "$x, $y lies under a button" }
            steps += "touch the map (%.0f,%.0f)".format(x, y)
            Phone.touch(x, y)
            Thread.sleep(500)
            settle()
        }
    }

    private fun onScreen(longitude: Double, latitude: Double): PointF = onMap { view, map ->
        val p: PointF = map.projection.toScreenLocation(LatLng(latitude, longitude))
        val corner = IntArray(2).also(view::getLocationOnScreen)
        check(p.x >= 0 && p.y >= 0 && p.x < view.width && p.y < view.height) { "$longitude, $latitude is off the map shown" }
        PointF(p.x + corner[0], p.y + corner[1])
    }

    /** Turns the phone, or its colours, with the page as it is: what was typed must still be there after. */
    fun turn(landscape: Boolean) {
        Phone.turn(landscape)
        until("the screen turned") { onActivity { it.resources.configuration.orientation == if (landscape) 2 else 1 } }
        settle()
    }

    fun dark(on: Boolean) {
        Phone.dark(on)
        until("the colours changed") { onActivity { it.resources.configuration.isNightModeActive == on } }
        settle()
    }

    // ---- What the user sees ----

    /** Waits until something says [text]. */
    fun see(text: String, seconds: Int = PATIENCE) {
        until("\"$text\"", seconds) { nodes(says(text)).isNotEmpty() || nodes(says(text), unmerged = true).isNotEmpty() }
        settle()
    }

    /** Scrolls the page in front until something says [text], when it is a long one. */
    fun scrollTo(text: String) {
        reach(text, null, 0)
    }

    fun scrollTo(@StringRes id: Int) = scrollTo(words(id))

    fun see(@StringRes id: Int, seconds: Int = PATIENCE) = see(words(id), seconds)

    /** Whether something says [text] now, without waiting. */
    fun shows(text: String): Boolean = nodes(says(text)).isNotEmpty() || nodes(says(text), unmerged = true).isNotEmpty()

    /** Waits until nothing says [text]. */
    fun gone(text: String, seconds: Int = PATIENCE) = until("\"$text\" gone", seconds) { !shows(text) }

    fun gone(@StringRes id: Int, seconds: Int = PATIENCE) = gone(words(id), seconds)

    /**
     * Waits until the map has really drawn something in [colour] (such as "#fdd835") at a place, or within [reach] pixels
     * of it: read from the screen, as MapLibre may leave out what it was given without a word. A see-through colour or one
     * under another comes out otherwise: give the one that is seen.
     */
    fun seeOnMap(colour: String, longitude: Double, latitude: Double, reach: Int = 16) {
        val wanted = Color.parseColor(colour)
        mapSettled()
        var nearest = 0
        val end = System.nanoTime() + PATIENCE * 1_000_000_000L
        while (true) {
            val at = onScreen(longitude, latitude)
            val screen = checkNotNull(Phone.automation.takeScreenshot()) { "no picture of the screen" }.let { s -> s.copy(Bitmap.Config.ARGB_8888, false).also { s.recycle() } }
            val near = (-reach..reach).flatMap { dy -> (-reach..reach).map { dx -> (at.x.toInt() + dx).coerceIn(0, screen.width - 1) to (at.y.toInt() + dy).coerceIn(0, screen.height - 1) } }
            fun away(c: Int) = maxOf(abs(Color.red(c) - Color.red(wanted)), abs(Color.green(c) - Color.green(wanted)), abs(Color.blue(c) - Color.blue(wanted)))
            nearest = near.map { (x, y) -> screen.getPixel(x, y) }.minBy(::away)
            screen.recycle()
            if (away(nearest) <= 24) return
            if (System.nanoTime() > end) throw AssertionError("nothing in $colour on the map at $longitude, $latitude; the nearest colour there is #%06x".format(nearest and 0xffffff))
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(200)
        }
    }

    /**
     * Whether the map has drawn something in [colour] anywhere on the way from one place to another (longitude, latitude), as
     * the screen shows it once the map stands still: for what comes at places a walk cannot tell, the teeth along a fault.
     */
    fun drawnAlong(colour: String, from: Pair<Double, Double>, to: Pair<Double, Double>): Boolean {
        val wanted = Color.parseColor(colour)
        mapSettled()
        val (a, b) = onScreen(from.first, from.second) to onScreen(to.first, to.second)
        val screen = checkNotNull(Phone.automation.takeScreenshot()) { "no picture of the screen" }.let { s -> s.copy(Bitmap.Config.ARGB_8888, false).also { s.recycle() } }
        fun away(c: Int) = maxOf(abs(Color.red(c) - Color.red(wanted)), abs(Color.green(c) - Color.green(wanted)), abs(Color.blue(c) - Color.blue(wanted)))
        val steps = 400
        return (0..steps).any { i ->
            val (x, y) = (a.x + (b.x - a.x) * i / steps).toInt() to (a.y + (b.y - a.y) * i / steps).toInt()
            x in 0 until screen.width && y in 0 until screen.height && away(screen.getPixel(x, y)) <= 24
        }.also { screen.recycle() }
    }

    /** Waits until nothing in [colour] is drawn at a place of the map, nor within [reach] pixels of it: what lay there is hidden, or under something else. */
    fun goneFromMap(colour: String, longitude: Double, latitude: Double, reach: Int = 16) {
        val wanted = Color.parseColor(colour)
        mapSettled()
        val end = System.nanoTime() + PATIENCE * 1_000_000_000L
        // Gone for a second and more: while the map is drawn anew there is nothing on it at all.
        var times = 0
        while (true) {
            val at = onScreen(longitude, latitude)
            val screen = checkNotNull(Phone.automation.takeScreenshot()) { "no picture of the screen" }.let { s -> s.copy(Bitmap.Config.ARGB_8888, false).also { s.recycle() } }
            val left = (-reach..reach).any { dy ->
                (-reach..reach).any { dx ->
                    val c = screen.getPixel((at.x.toInt() + dx).coerceIn(0, screen.width - 1), (at.y.toInt() + dy).coerceIn(0, screen.height - 1))
                    maxOf(abs(Color.red(c) - Color.red(wanted)), abs(Color.green(c) - Color.green(wanted)), abs(Color.blue(c) - Color.blue(wanted))) <= 24
                }
            }
            screen.recycle()
            times = if (left) 0 else times + 1
            if (times > 5) return
            if (System.nanoTime() > end) throw AssertionError("$colour is still on the map at $longitude, $latitude")
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(200)
        }
    }

    /** Waits until [met], for what the app does on its own time (reading a file, asking a server). */
    fun until(what: String, seconds: Int = PATIENCE, met: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (true) {
            compose.waitForIdle()
            inFrontAgain()
            if (met()) return
            if (System.nanoTime() > end) throw AssertionError("waited $seconds s for $what; the screen has:\n${tree()}")
            // The app's own clock (its delays, its animations) goes only as the test moves it.
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
        }
    }

    /**
     * A picture of the whole screen, with the map, the keyboard and the system's bars, kept as
     * <look>/<class>.<test>/<nn>-[name].png among CI's walk-screenshots. Words squeezed into a column of a few letters fail
     * the walk; words cut short are noted.
     */
    fun shot(name: String) {
        require(Regex("[a-z0-9-]+").matches(name)) { "$name: small letters, digits and - only" }
        settle()
        mapSettled()
        picture(name)
        note(name)
    }

    // ---- How it is done ----

    private fun picture(name: String) {
        steps += "shot $name, " + if (scenario == null) "no app" else nodes(SemanticsMatcher("in front", ::inFront)).take(60).mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }.joinToString(" / ")
        // An online project's pages do not let themselves be pictured (ADR 0018): only for the picture, they do.
        val secure = scenario != null && onActivity { a ->
            (a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0).also { if (it) a.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        }
        // A frame for what was just composed to reach the screen.
        Thread.sleep(if (secure) 500 else 120)
        val picture = Phone.automation.takeScreenshot()
        if (secure) onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
        val path = "$FOLDER/${look.folder}/$folder/${"%02d".format(++shots)}-$name"
        if (picture == null) {
            Phone.write("$path.txt", "no picture could be taken".encodeToByteArray())
            return
        }
        val png = ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        picture.recycle()
        Phone.write("$path.png", png)
    }

    // What a program can tell is wrong with the words on the screen, for whoever looks at the picture: in notes.txt, and
    // in the log of the CI run. Cut short may be meant (a long name on one line), squeezed never is.
    private fun note(name: String) {
        val found = nodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), unmerged = true).filter(::inFront).mapNotNull { node ->
            val shown = node.boundsInWindow
            if (shown.isEmpty) return@mapNotNull null
            val layout = ArrayList<TextLayoutResult>().also { l -> onActivity { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(l) } }.firstOrNull() ?: return@mapNotNull null
            val text = layout.layoutInput.text.text.replace('\n', ' ')
            val letter = layout.multiParagraph.getLineHeight(0)
            when {
                layout.lineCount > 3 && layout.size.width < 2.5f * letter -> "squeezed: $text"
                // By more than the rounding of its size to whole pixels.
                layout.isLineEllipsized(layout.lineCount - 1) || layout.multiParagraph.didExceedMaxLines ||
                    layout.multiParagraph.height - layout.size.height > 2 -> "cut short: $text (${layout.size.width} pixels for it)"
                // What the user can bring in by scrolling sideways (a table, a path) may well begin past the edge.
                node.size.width - shown.width > 4 && generateSequence(node.parent) { it.parent }.none { SemanticsProperties.HorizontalScrollAxisRange in it.config } -> "off the side: $text"
                else -> null
            }
        }
        if (found.isEmpty()) return
        notes += "%02d-%s".format(shots, name)
        notes += found.distinct().map { "  $it" }
        found.filter { it.startsWith("squeezed") }.let { if (it.isNotEmpty()) throw AssertionError("a word to a line, in picture $name: ${it.distinct().joinToString()}") }
    }

    private fun settle() = compose.waitForIdle()

    private fun says(text: String): SemanticsMatcher = hasText(text) or hasContentDescription(text)

    private fun nodes(matcher: SemanticsMatcher, unmerged: Boolean = false): List<SemanticsNode> =
        compose.onAllNodes(matcher, unmerged).fetchSemanticsNodes(atLeastOneRootRequired = false).filter(::placed)

    // A long list makes the row after the last on the screen ready before it is scrolled to: it has its words already, but
    // no place, and says it is at the list's top. The user does not see it.
    private fun placed(node: SemanticsNode): Boolean = generateSequence(node) { it.parent }.all { it.layoutInfo.isPlaced }

    // The emulator's own "System UI isn't responding" lies over the app now and then, on a slow computer: it is told to wait.
    // A window of the app's that has just opened or closed takes a moment too.
    private fun inFrontAgain() {
        if (scenario == null || nodes(SemanticsMatcher("in front", ::inFront)).isNotEmpty()) return
        val end = System.nanoTime() + 2_000_000_000L
        while (System.nanoTime() < end) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(50)
            if (nodes(SemanticsMatcher("in front", ::inFront)).isNotEmpty()) return
        }
        steps += "in front of the app: ${Phone.focus()}" + if (Phone.keepWaiting()) ", told to wait" else ""
    }

    // The page, or the dialog or menu over it: the one that has the phone's attention.
    private fun inFront(node: SemanticsNode): Boolean = (node.root as? ViewRootForTest)?.view?.hasWindowFocus() == true

    private fun reach(text: String, beside: String?, nth: Int?, only: SemanticsMatcher? = null): SemanticsNodeInteraction = reached(text, beside, nth, only).first

    // What says [text] and can be tapped, else what just says it, brought on the screen, clear of the keyboard and of the
    // buttons that float over a list; and whether the page was scrolled for it.
    private fun reached(text: String, beside: String?, nth: Int?, only: SemanticsMatcher? = null): Pair<SemanticsNodeInteraction, Boolean> {
        val wanted = if (only != null) listOf(says(text) and only) else listOf(says(text) and hasClickAction(), says(text))
        var found: SemanticsNodeInteraction? = null
        var scrolled = false
        until("\"$text\" to tap") {
            found = wanted.firstNotNullOfOrNull { pick(it, text, beside, nth) } ?: scrolledTo(text, wanted, beside, nth)?.also { scrolled = true }
            found != null
        }
        val node = found!!
        val first = node.fetchSemanticsNode().positionOnScreen
        runCatching { node.performScrollTo() }
        bringIn(node)
        // Three looks in a row at the same place: a page about to scroll stands still for the first.
        fun still() {
            var at = node.fetchSemanticsNode().positionOnScreen
            var same = 0
            until("the page to stand still") {
                compose.mainClock.advanceTimeBy(100)
                val now = node.fetchSemanticsNode().positionOnScreen
                same = if (now == at) same + 1 else 0
                at = now
                same >= 3
            }
        }
        still()
        // The last row of a list may lie under a button that floats over it: the user scrolls it clear, if the list goes on far enough.
        var over = above(node)
        repeat(3) {
            if (over == null) return@repeat
            scrollOn(node)
            still()
            over = above(node)
        }
        over?.let { throw AssertionError("\"$text\" lies under $it, however far the list is scrolled: a user cannot tap it") }
        if (node.fetchSemanticsNode().positionOnScreen != first) scrolled = true
        // A sheet that does not scroll loses what does not fit, on a phone held sideways or with big letters.
        // One that does scroll is scrolled again: its room may have become less meanwhile, as when a keyboard came back.
        until("\"$text\" to be on the screen: it lies off it, and nothing scrolls to it", seconds = 3) {
            !node.fetchSemanticsNode().boundsInWindow.isEmpty || run { bringIn(node); still(); !node.fetchSemanticsNode().boundsInWindow.isEmpty }
        }
        // A dialog moves up as the keyboard comes: a moment for that.
        fun under(): String? {
            val middle = node.fetchSemanticsNode().let { it.positionOnScreen.y + it.size.height / 2f }
            return Phone.keyboard()?.takeIf { middle >= it.top }?.let { "at $middle, the keyboard at $it" }
        }
        var tries = 0
        while (under() != null && tries++ < 20) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(100)
        }
        under()?.let { throw AssertionError("\"$text\" lies under the keyboard ($it): a user cannot tap it (hideKeyboard() if they would put it down first)") }
        return node to scrolled
    }

    // performScrollTo asks for one scroll, from where the node is just then: not enough where rows are still on their way
    // to their places, as in a list one of whose rows has just unfolded. Scrolled again until all of it that fits is in.
    private fun bringIn(node: SemanticsNodeInteraction) {
        repeat(8) {
            val n = node.fetchSemanticsNode()
            val at = n.positionInWindow
            var moved = false
            for (list in generateSequence(n.parent) { it.parent }.filter { SemanticsActions.ScrollBy in it.config }) {
                val room = list.boundsInWindow
                if (room.isEmpty) continue
                fun by(from: Float, size: Int, low: Float, high: Float) = if (from < low) from - low else if (from + size > high) minOf(from + size - high, from - low) else 0f
                val dx = if (SemanticsProperties.HorizontalScrollAxisRange in list.config) by(at.x, n.size.width, room.left, room.right) else 0f
                val dy = if (SemanticsProperties.VerticalScrollAxisRange in list.config) by(at.y, n.size.height, room.top, room.bottom) else 0f
                if (abs(dx) <= 1 && abs(dy) <= 1) continue
                onActivity { list.config[SemanticsActions.ScrollBy].action?.invoke(dx, dy) }
                moved = true
                break
            }
            settle()
            compose.mainClock.advanceTimeBy(300)
            settle()
            if (!moved || node.fetchSemanticsNode().positionInWindow == at) return
        }
    }

    // What can be tapped that is drawn over the middle of [node], and is no part of it.
    private fun above(node: SemanticsNodeInteraction): String? {
        val wanted = node.fetchSemanticsNode()
        val middle = wanted.boundsInWindow.center
        // In the order they are drawn, each before what it holds.
        val window = nodes(hasClickAction()).filter { it.root == wanted.root }
        val after = window.dropWhile { it.id != wanted.id }.drop(1)
        val parts = after.filter { generateSequence(it.parent) { p -> p.parent }.any { p -> p.id == wanted.id } }.map { it.id }.toSet()
        // A field to pick from has something to tap laid over it, in the same place of the page and as big as itself, that
        // opens the choice: that is the field. A round button over a small one is as big too, but is no part of its row.
        fun same(a: Rect, b: Rect) = maxOf(abs(a.left - b.left), abs(a.right - b.right), abs(a.top - b.top), abs(a.bottom - b.bottom)) <= 24
        val over = after.lastOrNull { it.id !in parts && middle in it.boundsInWindow && !(it.parent?.id == wanted.parent?.id && same(it.boundsInWindow, wanted.boundsInWindow)) } ?: return null
        return (over.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + over.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
            .joinToString(" ").ifEmpty { "a button" }
    }

    // Scrolls the list [node] is in on by the height of a big button.
    private fun scrollOn(node: SemanticsNodeInteraction) {
        val list = generateSequence(node.fetchSemanticsNode().parent) { it.parent }.firstOrNull { SemanticsActions.ScrollBy in it.config && SemanticsProperties.VerticalScrollAxisRange in it.config } ?: return
        val by = onActivity { 96 * it.resources.displayMetrics.density }
        onActivity { list.config[SemanticsActions.ScrollBy].action?.invoke(0f, by) }
        settle()
    }

    private fun pick(matcher: SemanticsMatcher, text: String, beside: String?, nth: Int?): SemanticsNodeInteraction? {
        val all = nodes(matcher).withIndex().toList()
        val here = all.filter { inFront(it.value) }.ifEmpty { all }
        if (here.isEmpty()) return null
        val chosen = when {
            beside != null -> {
                val row = nodes(says(beside), unmerged = true).filter(::inFront).firstOrNull() ?: return null
                here.minBy { abs(middle(it.value) - middle(row)) }.value
            }
            nth != null -> here.getOrNull(nth)?.value ?: return null
            here.size == 1 -> here.single().value
            else -> throw AssertionError("${here.size} things say \"$text\" (at ${here.joinToString { it.value.boundsInWindow.toString() }}): say which with beside or nth")
        }
        // By its own number, not by its place among those that say the same: that changes as the list is scrolled.
        return compose.onNode(SemanticsMatcher("\"$text\", node ${chosen.id}") { it.id == chosen.id })
    }

    private fun middle(node: SemanticsNode): Float = node.positionInWindow.y + node.size.height / 2f

    // A long list has only the rows on the screen: each list in front is scrolled until it has the one wanted.
    private fun scrolledTo(text: String, wanted: List<SemanticsMatcher>, beside: String?, nth: Int?): SemanticsNodeInteraction? {
        val lists = nodes(hasScrollToNodeAction()).withIndex().filter { inFront(it.value) }
        for (list in lists) {
            val there = runCatching { compose.onAllNodes(hasScrollToNodeAction())[list.index].performScrollToNode(says(beside ?: text)) }.isSuccess
            settle()
            if (!there) continue
            // Found, but only made ready and not yet on the screen: the list goes on by half of what it shows.
            repeat(4) {
                wanted.firstNotNullOfOrNull { pick(it, text, beside, nth) }?.let { return it }
                val half = list.value.boundsInWindow.height / 2
                onActivity { list.value.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, half) }
                settle()
                compose.mainClock.advanceTimeBy(300)
                settle()
            }
        }
        return null
    }

    private fun mapView(): MapView? = scenario?.let { onActivity { a -> find(a.window.decorView) } }

    private fun find(view: View): MapView? = when (view) {
        is MapView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
        else -> null
    }

    /** Runs [block] with the map, on the app's own thread. */
    fun <T> onMap(block: (MapView, MapLibreMap) -> T): T {
        val view = checkNotNull(mapView()) { "there is no map on the screen" }
        val done = CountDownLatch(1)
        var result: Result<T>? = null
        onActivity {
            view.getMapAsync { map ->
                result = runCatching { block(view, map) }
                done.countDown()
            }
        }
        check(done.await(10, TimeUnit.SECONDS)) { "the map did not come" }
        return result!!.getOrThrow()
    }

    // Waits for the map to have drawn all it has, but not for ever: tiles from the internet may never come.
    private fun mapSettled() {
        val view = mapView() ?: return
        val idle = CountDownLatch(1)
        val listener = MapView.OnDidBecomeIdleListener { idle.countDown() }
        onMap { _, map ->
            view.addOnDidBecomeIdleListener(listener)
            map.triggerRepaint()
        }
        idle.await(MAP_PATIENCE_MS, TimeUnit.MILLISECONDS)
        onActivity { view.removeOnDidBecomeIdleListener(listener) }
    }

    // All the words of all the windows, and what is ticked: other after a tap that did something, whatever still moves.
    private fun said(): List<String> = nodes(SemanticsMatcher("anything") { true }).map { n ->
        "${n.root.hashCode()} ${n.config.getOrNull(SemanticsProperties.Text)} ${n.config.getOrNull(SemanticsProperties.ContentDescription)} " +
            "${n.config.getOrNull(SemanticsProperties.Selected)} ${n.config.getOrNull(SemanticsProperties.ToggleableState)}"
    }

    // What is on the screen, for the log of a walk that failed: each window's words with where they are, * those that can
    // be tapped, the window in front first.
    private fun tree(): String = runCatching {
        nodes(SemanticsMatcher("anything") { true }).groupBy { it.root }.values.sortedByDescending { inFront(it.first()) }.joinToString("\n") { window ->
            (if (inFront(window.first())) "in front:" else "behind:") + window.mapNotNull { node ->
                val said = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.EditableText)?.let { "[$it]" } +
                    node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                // What is ticked, switched on or chosen, too: a switch says no more than that.
                val state = node.config.getOrNull(SemanticsProperties.ToggleableState)?.let { "<$it>" } ?: node.config.getOrNull(SemanticsProperties.Selected)?.let { if (it) "<chosen>" else "<not chosen>" }
                val words = (said.filterNotNull() + listOfNotNull(state)).joinToString(" | ")
                if (words.isEmpty()) return@mapNotNull null
                val at = node.boundsInWindow.let { b -> if (b.isEmpty) "off the screen" else "${b.left.toInt()},${b.top.toInt()} ${b.right.toInt()},${b.bottom.toInt()}" }
                "\n  ${if (SemanticsActions.OnClick in node.config) "*" else " "} $words  ($at)"
            }.joinToString("")
        }
    }.getOrElse { it.toString() }

    private inner class Prepared : ExternalResource() {
        override fun before() {
            assumeTrue("walks delete every project: on an emulator only", Phone.isEmulator)
            if (!withoutPermissions) Phone.grantAll()
            Phone.set(look)
            if (withoutPermissions) return
            // What the walk before left open goes, with its edits and the track it was recording.
            graph.tracks.discard()
            graph.guide = null
            runBlocking {
                graph.invoke(Editing.DISCARD_ALL)
                val closed = graph.invoke(Workspace.CLOSE)
                check(closed is Outcome.Done) { "$closed" }
            }
            graph.root.listFiles().orEmpty().forEach { it.deleteRecursively() }
            File(Phone.context.filesDir, "thumbnails").deleteRecursively()
            graph.settings.changeAddKind(LayerKind.POINT)
            graph.settings.changeToolbar(MapTool.DEFAULT)
            graph.cameras.clear()
            graph.views.clear()
        }

        override fun after() = Phone.leave()
    }

    private inner class Watched : TestWatcher() {
        override fun starting(description: Description) {
            folder = "${description.testClass.simpleName}.${description.methodName.substringBefore('[')}"
        }

        override fun failed(e: Throwable, description: Description) {
            runCatching { picture("FAILED") }
            runCatching { Phone.write("$FOLDER/${look.folder}/$folder/FAILED.txt", "$e\n\nwhat it did:\n${steps.takeLast(12).joinToString("\n") { "  $it" }}\n\nthe phone's own focus: ${Phone.focus()}\n\n${tree()}".encodeToByteArray()) }
        }

        override fun finished(description: Description) {
            if (notes.isNotEmpty()) runCatching { Phone.write("$FOLDER/${look.folder}/$folder/notes.txt", notes.joinToString("\n", postfix = "\n").encodeToByteArray()) }
            scenario?.close()
        }
    }

    companion object {
        /** Taken from the emulator after the tests (android/scripts/device-tests.sh). */
        const val FOLDER = "/data/local/tmp/walks"

        private const val PATIENCE = 15
        private const val MAP_PATIENCE_MS = 4_000L

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun looks(): List<Look> = Look.here()
    }
}
