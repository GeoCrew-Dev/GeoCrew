package org.geocrew.core.project

import kotlin.math.floor
import org.geocrew.core.project.Shapes.Xy

/**
 * Points grouped by DBSCAN on the plane (coordinates in metres, say): a
 * point with at least `least` points (itself among them) within `metres`
 * (on the edge counts) is a core; a cluster is the cores that reach each
 * other and the points within reach of them. Looked up in squares of
 * `metres`, so far-off points are never compared, and each point is put in
 * the queue once at most, so points heaped on one spot cannot fill the
 * memory.
 */
object Clusters {
    /** How many points the last [of] put in its queue in all: for a test that none goes in twice. */
    var queued = 0
        private set

    /**
     * The cluster of each of [places], numbered from 1 in the order of each
     * cluster's first core; null for no position or no cluster. A point within
     * reach of the cores of two clusters is in the first to reach it.
     */
    fun of(places: List<Xy?>, metres: Double, least: Int): List<Int?> {
        require(metres > 0 && metres.isFinite()) { "metres is more than 0" }
        require(least >= 1) { "least is at least 1" }
        fun square(v: Double) = floor(v / metres).toLong()
        val squares = HashMap<Pair<Long, Long>, MutableList<Int>>()
        places.forEachIndexed { i, p -> if (p != null) squares.getOrPut(square(p.x) to square(p.y)) { mutableListOf() } += i }
        fun near(i: Int): List<Int> {
            val p = places[i]!!
            val sx = square(p.x)
            val sy = square(p.y)
            val found = mutableListOf<Int>()
            for (x in sx - 1..sx + 1) for (y in sy - 1..sy + 1) {
                for (j in squares[x to y].orEmpty()) {
                    val q = places[j]!!
                    if ((q.x - p.x) * (q.x - p.x) + (q.y - p.y) * (q.y - p.y) <= metres * metres) found += j
                }
            }
            return found
        }
        queued = 0
        val cluster = arrayOfNulls<Int>(places.size)
        val visited = BooleanArray(places.size)
        val inQueue = BooleanArray(places.size)
        var next = 0
        for (i in places.indices) {
            LongWork.at(i, places.size)
            if (visited[i] || places[i] == null) continue
            visited[i] = true
            val around = near(i)
            if (around.size < least) continue
            next++
            cluster[i] = next
            val queue = ArrayDeque<Int>()
            inQueue[i] = true
            fun enqueue(js: List<Int>) {
                for (j in js) if (!inQueue[j]) { inQueue[j] = true; queued++; queue.addLast(j) }
            }
            enqueue(around)
            while (queue.isNotEmpty()) {
                LongWork.check()
                val j = queue.removeFirst()
                if (cluster[j] == null) cluster[j] = next
                if (visited[j]) continue
                visited[j] = true
                val further = near(j)
                if (further.size >= least) enqueue(further)
            }
        }
        return cluster.toList()
    }
}
