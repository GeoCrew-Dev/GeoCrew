package org.geocrew.core.project

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

/** What is asked of a line's runs comes to what going through every segment by hand comes to. */
class RunsTest {
    private val random = Random(20261223)

    // A ring that wavers in and out, off the grid, of [n] corners; some of them twice, and one far off its place.
    private fun ring(x: Double, y: Double, r: Double, n: Int): List<Xy> {
        val round = (0 until n).flatMap { i ->
            val a = 2 * PI * i / n
            val reach = r * (1 + 0.2 * sin(7 * a) + 0.03 * sin(61 * a)) * if (i == n / 3) 3.0 else 1.0
            val p = Xy(x + reach * cos(a), y + reach * sin(a))
            if (i % 50 == 7) listOf(p, p) else listOf(p)
        }
        return round + round.first()
    }

    private fun lines() = listOf(
        ring(0.0, 0.0, 10.0, 1500), ring(3.1, -2.7, 0.004, 40), ring(500_000.3, 3_386_000.7, 250.0, 333),
        listOf(Xy(1.0, 2.0)), listOf(Xy(1.0, 2.0), Xy(1.0, 2.0)), listOf(Xy(-3.0, 0.5), Xy(9.0, 0.5)), emptyList(),
        List(65) { Xy(it * 0.5, if (it % 2 == 0) 0.0 else 1.0) },
    )

    // Places all over and right on corners and edges.
    private fun places(line: List<Xy>): List<Xy> {
        val box = Shapes.box(line) ?: return listOf(Xy(0.0, 0.0))
        val (w, h) = box.maxX - box.minX + 1 to box.maxY - box.minY + 1
        return List(200) { Xy(box.minX - w / 4 + random.nextDouble() * w * 1.5, box.minY - h / 4 + random.nextDouble() * h * 1.5) } +
            line.filterIndexed { i, _ -> i % 37 == 0 } + line.zipWithNext().filterIndexed { i, _ -> i % 41 == 0 }.map { (a, b) -> Xy((a.x + b.x) / 2, (a.y + b.y) / 2) }
    }

    @Test
    fun theNearestPlaceAndWhatComesNearABox() {
        for (line in lines()) {
            val runs = Runs(line)
            for (p in places(line)) {
                val plain = (if (line.size == 1) listOf(hypot(p.x - line[0].x, p.y - line[0].y)) else line.zipWithNext { a, b -> Nearest.segment(p, a, b) }).minOrNull() ?: Double.POSITIVE_INFINITY
                assertEquals(plain, runs.distance(p))
                assertEquals(minOf(plain, 1.5), runs.distance(p, 1.5), "no farther than asked")
                val box = Shapes.Box(p.x - 0.3, p.y - 0.2, p.x + 0.1, p.y + 0.4)
                val near = ArrayList<Int>()
                runs.near(box) { near += it }
                assertEquals(line.zipWithNext().indices.filter { Runs.around(line[it], line[it + 1]).meets(box) }, near)
            }
        }
    }

    @Test
    fun whatLiesInAreasWithHolesAndParts() {
        val whole = ring(0.0, 0.0, 10.0, 1500)
        // One with a hole, not closed, an island in the hole as a part of its own, and a ring of two corners, which holds nothing.
        val areas = listOf(listOf(whole, ring(1.0, 1.0, 4.0, 200).dropLast(1), listOf(Xy(-1.0, 0.0), Xy(1.0, 0.0))), listOf(ring(1.0, 1.0, 1.0, 90)))
        val ground = Ground(areas)
        val asked = areas.flatten().flatMap(::places)
        assertEquals(asked.map { Shapes.inAreas(it, areas) }, asked.map(ground::holds))
        assertTrue(ground.holds(Xy(1.0, 1.0)) && !ground.holds(Xy(3.5, 1.0)) && ground.holds(Xy(-7.0, 0.1)), "the island, the hole, the area")
        assertTrue(whole.all(ground::edgeAt) && !ground.edgeAt(Xy(1.0, 1.0)))
        assertTrue(!Ground(emptyList()).holds(Xy(0.0, 0.0)))
    }

    /** Two rings that cross many times: found by every pair of segments, and by their runs; and two of a hundred thousand corners. */
    @Test
    fun longLinesCrossWhereEveryPairOfSegmentsSays() {
        val a = ring(0.0, 0.0, 10.0, 700)
        val b = ring(0.7, 0.4, 10.0, 900)
        val plain = a.zipWithNext().flatMap { (p, q) -> b.zipWithNext().flatMap { (c, d) -> Crossings.of(listOf(p, q), listOf(c, d)) } }
        val found = Crossings.of(a, b)
        assertTrue(found.size > 10, "${found.size}")
        assertTrue(plain.all { p -> found.any { hypot(it.x - p.x, it.y - p.y) < 1e-7 } } && found.all { p -> plain.any { hypot(it.x - p.x, it.y - p.y) < 1e-7 } })
        val from = System.nanoTime()
        val long = ring(0.0, 0.0, 10.0, 100_000)
        assertTrue(Crossings.of(long, ring(0.7, 0.4, 10.0, 100_000)).size > 10)
        assertTrue((System.nanoTime() - from) / 1_000_000_000 < 20, "a hundred thousand corners by a hundred thousand")
    }
}
