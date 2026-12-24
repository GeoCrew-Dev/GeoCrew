package org.geocrew.core.layers

/**
 * A node of the layer list (ADR 0017): a layer or a group of layers. [parent]
 * is the group a layer is in (null at the top; a group is always at the top,
 * groups do not nest), [sort] its place among the nodes beside it (none yet:
 * after those with one), and [made] breaks ties, as layers were listed in the
 * order they were made before they were put in order.
 */
data class TreeNode(val id: String, val group: Boolean, val parent: String? = null, val sort: Int? = null, val made: Int = 0)

/** Where a node goes: its group (null at the top) and its place there. */
data class Place(val parent: String?, val sort: Int)

/**
 * The layer list as a tree: the order of its nodes, the order layers are
 * drawn in, and the places that move a node. Pure: it reads nodes and gives
 * back places, the caller stores them.
 */
object LayerTree {
    /** The nodes at the top in order, each with its layers in order (none for a layer). */
    fun tree(nodes: List<TreeNode>): List<Pair<TreeNode, List<TreeNode>>> {
        val groups = nodes.filter { it.group }.map { it.id }.toSet()
        // A layer in a group that is not there any more is at the top.
        fun parentOf(n: TreeNode) = if (n.group) null else n.parent?.takeIf { it in groups }
        val order = compareBy<TreeNode>({ it.sort ?: Int.MAX_VALUE }, { it.made }, { it.id })
        val top = nodes.filter { parentOf(it) == null }.sortedWith(order)
        return top.map { node -> node to if (node.group) nodes.filter { parentOf(it) == node.id }.sortedWith(order) else emptyList() }
    }

    /** The layers in the order they are drawn, the first on top: each top node in turn, a group by its layers in turn. */
    fun drawOrder(nodes: List<TreeNode>): List<String> =
        tree(nodes).flatMap { (node, children) -> if (node.group) children.map { it.id } else listOf(node.id) }

    /**
     * The places that put node [id] at [index] among the nodes of group
     * [parent] (null for the top; a group always goes at the top), the first
     * place 0: every node at the top and in that group numbered in its new
     * order, so none is left without a place.
     */
    fun move(nodes: List<TreeNode>, id: String, parent: String?, index: Int): Map<String, Place> {
        val node = requireNotNull(nodes.firstOrNull { it.id == id }) { "there is no node $id" }
        val target = if (node.group) null else parent
        require(target == null || nodes.any { it.id == target && it.group }) { "there is no group $target" }
        val tree = tree(nodes)
        val top = tree.map { it.first.id }.toMutableList()
        val children = tree.associate { (n, c) -> n.id to c.map { it.id }.toMutableList() }
        // Out of where it was...
        top.remove(id)
        children.values.forEach { it.remove(id) }
        // ...and into its new place.
        val siblings = if (target == null) top else children.getValue(target)
        siblings.add(index.coerceIn(0, siblings.size), id)
        val places = LinkedHashMap<String, Place>()
        top.forEachIndexed { i, n -> places[n] = Place(null, i) }
        for ((group, list) in children) list.forEachIndexed { i, n -> places[n] = Place(group, i) }
        return places
    }

    /**
     * The places when group [group] goes: its layers take its place at the
     * top, in their order; the other nodes at the top keep theirs.
     */
    fun ungroup(nodes: List<TreeNode>, group: String): Map<String, Place> {
        require(nodes.any { it.id == group && it.group }) { "there is no group $group" }
        val top = tree(nodes).flatMap { (node, children) -> if (node.id == group) children.map { it.id } else listOf(node.id) }
        return top.withIndex().associate { (i, n) -> n to Place(null, i) }
    }

    /**
     * [nodes] with [sheets] (rasters, then basemaps) at the top level under all of them, in that order: as they were
     * drawn before they had places among the layers. The nodes at the top get places, so that all can be compared.
     */
    fun over(nodes: List<TreeNode>, sheets: List<String>): List<TreeNode> {
        val top = tree(nodes).withIndex().associate { (i, node) -> node.first.id to i }
        return nodes.map { n -> top[n.id]?.let { n.copy(parent = null, sort = it) } ?: n } + sheets.mapIndexed { i, id -> TreeNode(id, group = false, sort = top.size + i) }
    }

    /**
     * [nodes] once [sheets] (rasters, then basemaps) have places among the layers, with a place for each layer at the top that
     * has none: a teammate's new one goes right under the lowest layer, as the last of the layers, and never under a sheet
     * that is under them all. When two nodes at the top have one place, an older version of the app numbered the layers on
     * their own again: then they are as it drew them, layers over sheets.
     */
    fun whole(nodes: List<TreeNode>, sheets: List<String>): List<TreeNode> {
        val tree = tree(nodes)
        val top = tree.map { it.first }
        val placed = top.filter { it.sort != null }
        if (placed.distinctBy { it.sort }.size < placed.size) {
            val loose = top.map { it.id }.toSet().let { ids -> sheets.filter { it in ids } }
            return over(nodes.filter { it.id !in loose }, loose)
        }
        val new = top.filter { it.sort == null && it.id !in sheets }
        if (new.isEmpty()) return nodes
        val last = tree.filter { it.first.sort != null }.indexOfLast { (node, children) -> node.id !in sheets && (children.isEmpty() || children.any { it.id !in sheets }) }
        val at = (placed.take(last + 1) + new + placed.drop(last + 1)).withIndex().associate { (i, node) -> node.id to i }
        return nodes.map { n -> at[n.id]?.let { n.copy(parent = null, sort = it) } ?: n }
    }

    /**
     * [order] with its layers as [wanted] has them, and the sheets between them so that none covers a layer it did not
     * cover: each goes right under the last of the layers it was under, in their new order. The order of the layers is the
     * team's, where the sheets lie is this phone's.
     */
    fun reorder(order: List<String>, wanted: List<String>): List<String> {
        val rank = wanted.withIndex().associate { (i, id) -> id to i }
        val under = HashMap<Int, MutableList<String>>()
        var passed = -1
        for (id in order) rank[id]?.let { passed = maxOf(passed, it) } ?: run { under.getOrPut(passed) { ArrayList() } += id }
        return under[-1].orEmpty() + wanted.flatMapIndexed { i, id -> listOf(id) + under[i].orEmpty() }
    }

    /** The place among the nodes beside it that puts node [id] right over node [other], or right under it with [under]: the group, and the index for [move]. */
    fun beside(nodes: List<TreeNode>, id: String, other: String, under: Boolean = false): Pair<String?, Int> {
        val tree = tree(nodes.filter { it.id != id })
        val top = tree.indexOfFirst { it.first.id == other }
        if (top >= 0) return null to top + if (under) 1 else 0
        val (group, inside) = requireNotNull(tree.firstOrNull { (_, c) -> c.any { it.id == other } }) { "there is no node $other" }
        return group.id to inside.indexOfFirst { it.id == other } + if (under) 1 else 0
    }

    /**
     * [order] with those of its ids that are of one kind ([ours]) as [wanted] has them: those not in it go, new ones come
     * right over the next of their kind (under the one before, for the last; at the end when there is none), and one that is
     * where [wanted] has it among its kind stays where it is among the others. [moved] is the one that was moved, if one was:
     * it goes, and not those it passed.
     */
    fun follow(order: List<String>, wanted: List<String>, moved: String? = null, ours: (String) -> Boolean): List<String> {
        val now = order.filterTo(ArrayList()) { it != moved && (!ours(it) || it in wanted) }
        for ((i, id) in wanted.withIndex()) {
            val before = if (i == 0) -1 else now.indexOf(wanted[i - 1])
            if (now.indexOf(id) > before) continue
            now.remove(id)
            val after = wanted.drop(i + 1).map(now::indexOf).firstOrNull { it >= 0 }
            val last = if (i == 0) -1 else now.indexOf(wanted[i - 1])
            now.add(if (after != null && after > last) after else if (last >= 0) last + 1 else now.size, id)
        }
        return now
    }

    /** One sheet of what the map draws, from the top down: a run of vector layers that nothing lies between, or a raster or basemap on its own ([sheet]). */
    data class Slot(val sheet: String?, val layers: List<String>)

    /**
     * [order] (what is drawn, the first on top) as sheets: the first is always a run of layers, empty when a raster or a
     * basemap ([sheet]) is on top of everything.
     */
    fun slots(order: List<String>, sheet: (String) -> Boolean): List<Slot> {
        val slots = arrayListOf(Slot(null, emptyList()))
        for (id in order) {
            val last = slots.last()
            if (sheet(id)) slots += Slot(id, emptyList()) else if (last.sheet == null) slots[slots.size - 1] = Slot(null, last.layers + id) else slots += Slot(null, listOf(id))
        }
        return slots
    }

    /** Which of [there] can stay as they are for [there] to become [wanted], the others taken out and put back in: as many as can. */
    fun kept(there: List<String>, wanted: List<String>): Set<String> {
        val n = there.size
        val m = wanted.size
        val best = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) best[i][j] = if (there[i] == wanted[j]) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
        val kept = HashSet<String>()
        var i = 0
        var j = 0
        while (i < n && j < m) if (there[i] == wanted[j]) { kept += there[i]; i++; j++ } else if (best[i + 1][j] >= best[i][j + 1]) i++ else j++
        return kept
    }

    /** Whether any node has been put in its place: then a new layer goes on top, as in QGIS; else it goes last, as made. */
    fun ordered(nodes: List<TreeNode>): Boolean = nodes.any { it.sort != null }
}
