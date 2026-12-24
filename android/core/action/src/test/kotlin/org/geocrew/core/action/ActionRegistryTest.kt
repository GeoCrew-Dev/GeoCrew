package org.geocrew.core.action

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

private val pointParams = json(
    """{"type": "object", "additionalProperties": false, "required": ["name"],
       "properties": {"name": {"type": "string"}, "elev": {"type": "number"}, "count": {"type": "integer"},
                      "kind": {"enum": ["rock", "water"]}, "tags": {"type": "array", "items": {"type": "string"}}}}""",
)

/** A counter the tests act on: add moves it up, its undo moves it back and redo up again. */
private class Counter(
    private val stability: Stability = Stability.STABLE,
    private val id: String = "counter.add",
    private val aliases: List<String> = emptyList(),
    private val scope: String? = null,
) : Action {
    var value = 0
    val callers = mutableListOf<Caller>()
    override val spec = ActionSpec(id, "Add", "Adds one", pointParams, Risk.EDIT, stability, aliases)
    override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
        callers += caller
        if (params["name"] == JsonPrimitive("boom")) error("it broke")
        if (params["name"] == JsonPrimitive("no")) return ActionResult.Failed("refused", "not today")
        value++
        return ActionResult.Done(JsonPrimitive(value), Undo(scope, redo = { value++ }) { value-- })
    }
}

/** An action whose run is [body], given the registry to call aside on. */
private class Body(id: String, private val body: suspend () -> ActionResult) : Action {
    override val spec = ActionSpec(id, id, "", json("""{"type": "object"}"""), Risk.EDIT, Stability.STABLE)
    override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body()
}

private fun CountDownLatch.waits(): Boolean = await(5, TimeUnit.SECONDS)

class ActionRegistryTest {
    private val ok = json("""{"name": "D001"}""")

    @Test
    fun runsByIdAndAlias() = runTest {
        val counter = Counter(aliases = listOf("counter.plus"))
        val registry = ActionRegistry().apply { register(counter) }
        assertEquals(Outcome.Done(JsonPrimitive(1)), registry.invoke(Caller.USER, "counter.add", ok))
        assertEquals(Outcome.Done(JsonPrimitive(2)), registry.invoke(Caller.USER, "counter.plus", ok))
        assertEquals(Outcome.Unknown, registry.invoke(Caller.USER, "counter.fly", ok))
        assertEquals(listOf(ActionRegistry.UNDO, ActionRegistry.REDO, "counter.add"), registry.specs().map { it.id })
    }

    @Test
    fun namesAreUnique() {
        val registry = ActionRegistry().apply { register(Counter(aliases = listOf("counter.plus"))) }
        assertFailsWith<IllegalArgumentException> { registry.register(Counter()) }
        assertFailsWith<IllegalArgumentException> { registry.register(Counter(id = "counter.plus")) }
        assertFailsWith<IllegalArgumentException> { registry.register(Counter(id = "other", aliases = listOf("counter.add"))) }
    }

    @Test
    fun checksParameters() = runTest {
        val counter = Counter()
        val registry = ActionRegistry().apply { register(counter) }
        for ((params, why) in listOf(
            """{}""" to "params.name is required",
            """{"name": 3}""" to "params.name must be string",
            """{"name": "a", "elev": "high"}""" to "params.elev must be number",
            """{"name": "a", "count": 1.5}""" to "params.count must be integer",
            """{"name": "a", "kind": "fire"}""" to "params.kind must be one of [\"rock\",\"water\"]",
            """{"name": "a", "tags": ["x", 1]}""" to "params.tags[1] must be string",
            """{"name": "a", "colour": "red"}""" to "params.colour is not a parameter",
        )) {
            assertEquals(Outcome.Invalid(why), registry.invoke(Caller.USER, "counter.add", json(params)))
        }
        assertEquals(0, counter.value, "an invalid call must not run")
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "counter.add", json("""{"name": "a", "elev": 12, "count": 3, "kind": "rock", "tags": ["x"]}""")))
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "counter.add", json("""{"name": "a", "count": 2.0}""")))
    }

    @Test
    fun stabilityLimitsWhoMayCall() = runTest {
        val preview = Counter(Stability.PREVIEW, "preview.add")
        val internal = Counter(Stability.INTERNAL, "internal.add")
        val registry = ActionRegistry().apply { register(preview); register(internal) }
        assertIs<Outcome.Done>(registry.invoke(Caller.AI, "preview.add", ok))
        assertIs<Outcome.Denied>(registry.invoke(Caller.PLUGIN, "preview.add", ok))
        assertIs<Outcome.Denied>(registry.invoke(Caller.MCP, "preview.add", ok))
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "internal.add", ok))
        assertIs<Outcome.Denied>(registry.invoke(Caller.AI, "internal.add", ok))
        assertEquals(listOf(Caller.AI), preview.callers)
    }

    @Test
    fun theGateDecides() = runTest {
        val counter = Counter()
        val registry = ActionRegistry(gate = { caller, spec, _ ->
            if (caller == Caller.AI && spec.risk == Risk.EDIT) "the leader keeps edits away from the AI" else null
        }).apply { register(counter) }
        assertEquals(Outcome.Denied("the leader keeps edits away from the AI"), registry.invoke(Caller.AI, "counter.add", ok))
        assertEquals(0, counter.value)
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "counter.add", ok))
    }

    @Test
    fun failuresAreReportedNotThrown() = runTest {
        val registry = ActionRegistry().apply { register(Counter()) }
        assertEquals(Outcome.Failed("refused", "not today"), registry.invoke(Caller.USER, "counter.add", json("""{"name": "no"}""")))
        assertEquals(Outcome.Failed("error", "it broke"), registry.invoke(Caller.USER, "counter.add", json("""{"name": "boom"}""")))
        assertFalse(registry.canUndo(), "nothing to take back after failures")
    }

    private suspend fun ActionRegistry.undo(scope: String? = null) =
        invoke(Caller.USER, ActionRegistry.UNDO, scope?.let { json("""{"scope": "$it"}""") } ?: JsonObject(emptyMap()))

    private suspend fun ActionRegistry.redo(scope: String? = null) =
        invoke(Caller.USER, ActionRegistry.REDO, scope?.let { json("""{"scope": "$it"}""") } ?: JsonObject(emptyMap()))

    @Test
    fun undoAndRedoWalkTheHistory() = runTest {
        val counter = Counter()
        val registry = ActionRegistry().apply { register(counter) }
        repeat(2) { registry.invoke(Caller.USER, "counter.add", ok) }
        assertTrue(registry.canUndo())
        assertFalse(registry.canRedo())
        assertIs<Outcome.Done>(registry.undo())
        assertEquals(1, counter.value)
        assertIs<Outcome.Done>(registry.undo())
        assertEquals(0, counter.value)
        assertEquals(Outcome.Failed("nothing", "there is nothing to undo"), registry.undo())
        assertIs<Outcome.Done>(registry.redo())
        assertEquals(1, counter.value)
        assertTrue(registry.canUndo() && registry.canRedo())
        registry.invoke(Caller.USER, "counter.add", ok)
        assertFalse(registry.canRedo(), "a new run starts a new line of history")
        assertEquals(Outcome.Failed("nothing", "there is nothing to redo"), registry.redo())
    }

    @Test
    fun eachScopeKeepsItsOwnHistory() = runTest {
        val a = Counter(id = "a.add", scope = "layer:a")
        val b = Counter(id = "b.add", scope = "layer:b")
        val save = object : Action {
            override val spec = ActionSpec("a.save", "Save", "", json("""{"type": "object"}"""), Risk.EDIT, Stability.STABLE)
            override suspend fun run(caller: Caller, params: JsonObject) = ActionResult.Done(endsUndo = listOf("layer:a"))
        }
        val registry = ActionRegistry().apply { register(a); register(b); register(save) }
        registry.invoke(Caller.USER, "a.add", ok)
        registry.invoke(Caller.USER, "b.add", ok)
        registry.invoke(Caller.USER, "a.add", ok)
        assertFalse(registry.canUndo(), "nothing in the general scope")
        assertIs<Outcome.Done>(registry.undo("layer:b"))
        assertEquals(2 to 0, a.value to b.value)
        registry.invoke(Caller.USER, "a.save")
        assertFalse(registry.canUndo("layer:a"), "saving ends the layer's undo history")
        assertTrue(registry.canRedo("layer:b"))
        assertIs<Outcome.Failed>(registry.undo("layer:a"))
        assertEquals(2, a.value)
    }

    @Test
    fun aFailureEndsTheHistoriesItSaysEnded() = runTest {
        val a = Counter(id = "a.add", scope = "layer:a")
        val refused = object : Action {
            override val spec = ActionSpec("a.change", "Change", "", json("""{"type": "object"}"""), Risk.EDIT, Stability.STABLE)
            override suspend fun run(caller: Caller, params: JsonObject) = ActionResult.Failed("stale", "refused", endsUndo = listOf("layer:a"))
        }
        val registry = ActionRegistry().apply { register(a); register(refused) }
        registry.invoke(Caller.USER, "a.add", ok)
        assertIs<Outcome.Failed>(registry.invoke(Caller.USER, "a.change"))
        assertFalse(registry.canUndo("layer:a"), "editing stopped before the refusal")
    }

    @Test
    fun historyCanBeReadDuringARun() = runTest {
        lateinit var registry: ActionRegistry
        var seen: Boolean? = null
        val peek = object : Action {
            override val spec = ActionSpec("peek", "Peek", "", json("""{"type": "object"}"""), Risk.VIEW, Stability.STABLE)
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                seen = registry.canUndo()
                return ActionResult.Done()
            }
        }
        registry = ActionRegistry().apply { register(Counter()); register(peek) }
        registry.invoke(Caller.USER, "counter.add", ok)
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "peek"))
        assertEquals(true, seen)
    }

    @Test
    fun undoReachesBackALimitedWay() = runTest {
        val counter = Counter()
        val registry = ActionRegistry().apply { register(counter) }
        repeat(ActionRegistry.MAX_UNDO + 5) { registry.invoke(Caller.USER, "counter.add", ok) }
        var undone = 0
        while (registry.undo() is Outcome.Done) undone++
        assertEquals(ActionRegistry.MAX_UNDO, undone)
        assertEquals(5, counter.value)
    }

    @Test
    fun undoGoesThroughTheGateAndTheLog() = runTest {
        val log = mutableListOf<LogEntry>()
        val counter = Counter()
        val registry = ActionRegistry(
            gate = { caller, spec, _ -> if (caller == Caller.AI && spec.id == ActionRegistry.UNDO) "not for the AI" else null },
            log = { log += it },
        ).apply { register(counter) }
        registry.invoke(Caller.USER, "counter.add", ok)
        assertEquals(Outcome.Denied("not for the AI"), registry.invoke(Caller.AI, ActionRegistry.UNDO))
        assertEquals(Outcome.Denied("app.undo is preview, not open to plugin"), registry.invoke(Caller.PLUGIN, ActionRegistry.UNDO))
        assertEquals(1, counter.value)
        registry.undo()
        assertEquals(0, counter.value)
        assertEquals(listOf("counter.add", "app.undo", "app.undo", "app.undo"), log.map { it.action })
        assertIs<Outcome.Invalid>(registry.invoke(Caller.USER, ActionRegistry.UNDO, json("""{"scope": 3}""")))
    }

    @Test
    fun cancellingTheCallerIsNotAFailure() = runTest {
        val slow = object : Action {
            override val spec = ActionSpec("slow", "Slow", "", json("""{"type": "object"}"""), Risk.VIEW, Stability.STABLE)
            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val log = mutableListOf<LogEntry>()
        val registry = ActionRegistry(log = { log += it }).apply { register(slow) }
        val job = launch { registry.invoke(Caller.AI, "slow") }
        testScheduler.runCurrent()
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(log.isEmpty(), "a cancelled call is not logged as a failure")
    }

    @Test
    fun runningOutOfMemoryIsAFailureOfTheActionAndTheNextOneRuns() = runTest {
        val counter = Counter()
        val log = mutableListOf<LogEntry>()
        val registry = ActionRegistry(log = { log += it })
        registry.apply {
            register(Body("greedy") { throw OutOfMemoryError("Failed to allocate a 268435472 byte allocation") })
            register(Body("greedier") { aside { throw OutOfMemoryError("while waiting") } })
            register(counter)
        }
        registry.invoke(Caller.USER, "counter.add", json("""{"name": "one"}"""))
        for (name in listOf("greedy", "greedier")) {
            assertEquals(ActionRegistry.OUT_OF_MEMORY, assertIs<Outcome.Failed>(registry.invoke(Caller.USER, name)).code)
        }
        assertEquals(3, log.size, "said in the log like any failure")
        // The lock is free, and what was done before can still be taken back.
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.UNDO))
        assertEquals(0, counter.value)
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "counter.add", json("""{"name": "again"}""")))
        // Any other Error is a fault of the app's own: it still comes out.
        val broken = ActionRegistry().apply { register(Body("broken") { throw NoSuchMethodError("gone") }) }
        assertFailsWith<NoSuchMethodError> { broken.invoke(Caller.USER, "broken") }
    }

    @Test
    fun everyCallIsLogged() = runTest {
        val log = mutableListOf<LogEntry>()
        val registry = ActionRegistry(log = { log += it }).apply { register(Counter(Stability.PREVIEW)) }
        registry.invoke(Caller.USER, "counter.add", ok)
        registry.invoke(Caller.PLUGIN, "counter.add", ok)
        registry.invoke(Caller.USER, "counter.add", json("{}"))
        registry.invoke(Caller.USER, "nope", ok)
        assertEquals(listOf("counter.add", "counter.add", "counter.add", "nope"), log.map { it.action })
        assertIs<Outcome.Done>(log[0].outcome)
        assertIs<Outcome.Denied>(log[1].outcome)
        assertIs<Outcome.Invalid>(log[2].outcome)
        assertEquals(Outcome.Unknown, log[3].outcome)
        assertEquals(Caller.PLUGIN, log[1].caller)
    }

    @Test
    fun paramsMustDescribeAnObject() {
        val bad = object : Action {
            override val spec = ActionSpec("bad", "Bad", "", json("""{"type": "string"}"""), Risk.VIEW, Stability.STABLE)
            override suspend fun run(caller: Caller, params: JsonObject) = ActionResult.Done()
        }
        assertFailsWith<IllegalArgumentException> { ActionRegistry().register(bad) }
        assertNull(Schema.check(pointParams, ok))
    }

    @Test
    fun otherActionsRunWhileOneWaitsAside() = runBlocking {
        val registry = ActionRegistry()
        val counter = Counter()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        registry.register(counter)
        registry.register(Body("slow.wait") { registry.aside { inside.countDown(); check(release.waits()) }; ActionResult.Done() })
        val slow = async(Dispatchers.IO) { registry.invoke(Caller.USER, "slow.wait") }
        assertTrue(inside.waits())
        // Without aside this would wait for the slow one, which waits for it: the timeout would end the test.
        assertEquals(Outcome.Done(JsonPrimitive(1)), withTimeout(5_000) { registry.invoke(Caller.USER, "counter.add", ok) })
        release.countDown()
        assertEquals(Outcome.Done(), withTimeout(5_000) { slow.await() })
    }

    @Test
    fun theLockIsBackAfterTheBlockThrows() = runBlocking {
        val registry = ActionRegistry()
        val counter = Counter()
        val thrown = CountDownLatch(1)
        val hold = CountDownLatch(1)
        registry.register(counter)
        registry.register(
            Body("throws.aside") {
                val e = runCatching { registry.aside { error("the network went") } }.exceptionOrNull()
                assertEquals("the network went", e?.message)
                thrown.countDown()
                check(hold.waits())
                ActionResult.Done()
            },
        )
        val throwing = async(Dispatchers.IO) { registry.invoke(Caller.USER, "throws.aside") }
        assertTrue(thrown.waits())
        val other = async(Dispatchers.IO) { registry.invoke(Caller.USER, "counter.add", ok) }
        delay(300)
        assertEquals(0, counter.value, "the lock is held again once the block has thrown")
        hold.countDown()
        assertEquals(Outcome.Done(), withTimeout(5_000) { throwing.await() })
        assertEquals(Outcome.Done(JsonPrimitive(1)), withTimeout(5_000) { other.await() })
    }

    @Test
    fun theOneAsideGoesOnOnlyOnceTheOtherIsDone() = runBlocking {
        val registry = ActionRegistry()
        val order = Collections.synchronizedList(mutableListOf<String>())
        val inside = CountDownLatch(1)
        val blockDone = CountDownLatch(1)
        val otherIn = CountDownLatch(1)
        val otherGo = CountDownLatch(1)
        registry.register(
            Body("slow.wait") {
                registry.aside {
                    inside.countDown()
                    check(otherIn.waits())
                    order += "block done"
                }
                blockDone.countDown()
                order += "slow goes on"
                ActionResult.Done()
            },
        )
        registry.register(
            Body("other.run") {
                otherIn.countDown()
                check(otherGo.waits())
                order += "other done"
                ActionResult.Done()
            },
        )
        val slow = async(Dispatchers.IO) { registry.invoke(Caller.USER, "slow.wait") }
        assertTrue(inside.waits())
        val other = async(Dispatchers.IO) { registry.invoke(Caller.USER, "other.run") }
        // The block is done while the other holds the lock: the slow one waits for it.
        assertFalse(blockDone.await(300, TimeUnit.MILLISECONDS))
        otherGo.countDown()
        withTimeout(5_000) { other.await(); slow.await() }
        assertEquals(listOf("block done", "other done", "slow goes on"), order)
    }

    @Test
    fun anUrgentActionRunsBesideAnother() = runBlocking {
        val registry = ActionRegistry()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        registry.register(Body("minutes") { started.countDown(); check(finish.waits()); ActionResult.Done() })
        registry.register(object : Action {
            override val spec = ActionSpec("help", "Help", "", json("""{"type": "object"}"""), Risk.SEND, Stability.STABLE, urgent = true)
            // It waits on the server as others do, with no lock to let go.
            override suspend fun run(caller: Caller, params: JsonObject) = ActionResult.Done(JsonPrimitive(registry.aside { 7 }))
        })
        val minutes = async(Dispatchers.IO) { registry.invoke(Caller.USER, "minutes") }
        check(started.waits())
        assertEquals(Outcome.Done(JsonPrimitive(7)), withTimeout(2_000) { registry.invoke(Caller.USER, "help") })
        finish.countDown()
        assertIs<Outcome.Done>(minutes.await())
        // The lock is whole after it.
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, "help"))
        Unit
    }

    @Test
    fun asideIsOnlyForARun() {
        val registry = ActionRegistry()
        assertFailsWith<IllegalStateException> { registry.aside { 1 } }
    }

    // ADR 0010: stable to every caller, preview to the user and the AI, internal to the user alone.
    @Test
    fun eachStabilityOpensToTheCallersTheAdrNames() {
        val open = Stability.entries.associateWith { s -> Caller.entries.filter { s.opensTo(it) }.toSet() }
        assertEquals(Caller.entries.toSet(), open[Stability.STABLE])
        assertEquals(setOf(Caller.USER, Caller.AI), open[Stability.PREVIEW])
        assertEquals(setOf(Caller.USER), open[Stability.INTERNAL])
    }

    @Test
    fun onlyASchemaWhoseTypeIsTheWordObjectIsAnObjectSchema() {
        fun schema(s: String) = Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
        assertTrue(Schema.isObjectSchema(schema("""{"type": "object"}""")))
        assertTrue(Schema.isObjectSchema(schema("""{"type": "object", "properties": {}}""")))
        for (no in listOf("""{}""", """{"type": "array"}""", """{"type": "Object"}""", """{"type": ["object", "null"]}""", """{"type": null}""", """{"properties": {"a": {"type": "object"}}}"""))
            assertFalse(Schema.isObjectSchema(schema(no)), no)
    }
}
