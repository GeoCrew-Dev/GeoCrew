package org.geocrew.core.layers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LayerTreeTest {
    // Writes [places] back into [nodes], as the project does.
    private fun apply(nodes: List<TreeNode>, places: Map<String, Place>) =
        nodes.map { n -> places[n.id]?.let { n.copy(parent = it.parent, sort = it.sort) } ?: n }

    private val unordered = listOf(TreeNode("a", false, made = 0), TreeNode("b", false, made = 1), TreeNode("c", false, made = 2))

    @Test
    fun anUnorderedListGoesByWhenLayersWereMade() {
        assertEquals(listOf("a", "b", "c"), LayerTree.drawOrder(unordered))
        assertFalse(LayerTree.ordered(unordered))
    }

    @Test
    fun aGroupDrawsItsLayersTogetherWhereItIs() {
        var nodes = unordered + TreeNode("g", true)
        nodes = apply(nodes, LayerTree.move(nodes, "g", null, 1))
        nodes = apply(nodes, LayerTree.move(nodes, "c", "g", 0))
        nodes = apply(nodes, LayerTree.move(nodes, "a", "g", 5))
        // a went into the group from the top, past the end of it: last there.
        assertEquals(listOf("g", "b"), LayerTree.tree(nodes).map { it.first.id })
        assertEquals(listOf("c", "a"), LayerTree.tree(nodes).first().second.map { it.id })
        assertEquals(listOf("c", "a", "b"), LayerTree.drawOrder(nodes))
        assertTrue(LayerTree.ordered(nodes))
        assertTrue(nodes.filter { !it.group }.all { it.sort != null }, "every layer has its place once one is moved")

        // Up within the group, then out of it to the top.
        nodes = apply(nodes, LayerTree.move(nodes, "a", "g", 0))
        assertEquals(listOf("a", "c", "b"), LayerTree.drawOrder(nodes))
        nodes = apply(nodes, LayerTree.move(nodes, "a", null, 0))
        assertEquals(listOf("a", "g", "b"), LayerTree.tree(nodes).map { it.first.id })
        assertEquals(listOf("a", "c", "b"), LayerTree.drawOrder(nodes))
    }

    @Test
    fun groupsStayAtTheTopAndAnEmptyOneDrawsNothing() {
        var nodes = unordered + TreeNode("g", true) + TreeNode("h", true)
        nodes = apply(nodes, LayerTree.move(nodes, "h", "g", 0))
        assertEquals(null, nodes.single { it.id == "h" }.parent, "groups do not nest")
        assertEquals(listOf("a", "b", "c"), LayerTree.drawOrder(nodes))
        assertFailsWith<IllegalArgumentException> { LayerTree.move(nodes, "a", "nowhere", 0) }
        assertFailsWith<IllegalArgumentException> { LayerTree.move(nodes, "a", "b", 0) }
    }

    @Test
    fun aLayerOfAGroupThatHasGoneIsAtTheTop() {
        val nodes = listOf(TreeNode("a", false, parent = "gone", sort = 1), TreeNode("b", false, sort = 0))
        assertEquals(listOf("b", "a"), LayerTree.drawOrder(nodes))
    }

    @Test
    fun ungroupingPutsTheLayersWhereTheGroupWas() {
        var nodes = unordered + TreeNode("g", true)
        nodes = apply(nodes, LayerTree.move(nodes, "g", null, 1))
        nodes = apply(nodes, LayerTree.move(nodes, "b", "g", 0))
        nodes = apply(nodes, LayerTree.move(nodes, "c", "g", 1))
        assertEquals(listOf("a", "g"), LayerTree.tree(nodes).map { it.first.id })
        val places = LayerTree.ungroup(nodes, "g")
        assertEquals(setOf("a", "b", "c"), places.keys)
        nodes = apply(nodes.filter { it.id != "g" }, places)
        assertEquals(listOf("a", "b", "c"), LayerTree.drawOrder(nodes))
        assertTrue(nodes.all { it.parent == null })
    }

    @Test
    fun rastersAndBasemapsOfAProjectOfBeforeAreUnderItsLayers() {
        // Layers never put in order beside a group that was, as an old project can be.
        val nodes = listOf(TreeNode("a", false, made = 0), TreeNode("b", false, made = 1), TreeNode("c", false, parent = "g", sort = 0, made = 2), TreeNode("g", true, sort = 0))
        val over = LayerTree.over(nodes, listOf("r1", "r2", "m"))
        assertEquals(LayerTree.drawOrder(nodes) + listOf("r1", "r2", "m"), LayerTree.drawOrder(over))
        assertEquals(listOf("c", "a", "r1", "b", "r2", "m"), LayerTree.drawOrder(apply(over, LayerTree.move(over, "r1", null, 2))))
    }

    @Test
    fun aNodeGoesBesideAnother() {
        val nodes = LayerTree.over(listOf(TreeNode("a", false), TreeNode("g", true, sort = 0), TreeNode("c", false, parent = "g", sort = 0), TreeNode("d", false, parent = "g", sort = 1)), listOf("r1", "r2"))
        assertEquals(null to 2, LayerTree.beside(nodes, "r2", "r1"))
        assertEquals(null to 2, LayerTree.beside(nodes, "r1", "r2"), "counted without itself")
        assertEquals("g" to 2, LayerTree.beside(nodes, "r1", "d", under = true))
        assertFailsWith<IllegalArgumentException> { LayerTree.beside(nodes, "a", "x") }
    }

    @Test
    fun basemapsMoveAmongThemselvesAndTheRestStays() {
        val ours = { id: String -> id.startsWith("m") }
        val order = listOf("m1", "a", "m2", "b", "m3")
        assertEquals(order, LayerTree.follow(order, listOf("m1", "m2", "m3"), ours = ours))
        assertEquals(listOf("a", "m2", "b", "m3"), LayerTree.follow(order, listOf("m2", "m3"), ours = ours), "one that goes")
        assertEquals(listOf("m1", "a", "m9", "m2", "b", "m3"), LayerTree.follow(order, listOf("m1", "m9", "m2", "m3"), ours = ours), "a new one right over the next")
        assertEquals(order + "m9", LayerTree.follow(order, listOf("m1", "m2", "m3", "m9"), ours = ours))
        assertEquals(listOf("m3", "m1", "a", "m2", "b"), LayerTree.follow(order, listOf("m3", "m1", "m2"), moved = "m3", ours = ours), "the one moved goes, not those it passed")
        assertEquals(listOf("a", "m2", "b", "m1", "m3"), LayerTree.follow(order, listOf("m2", "m1", "m3"), ours = ours), "without knowing which was moved, the later one goes, right over the next")
        assertEquals(listOf("a", "b", "m9"), LayerTree.follow(listOf("a", "b"), listOf("m9"), ours = ours))
        assertEquals(listOf("a", "b"), LayerTree.follow(order, emptyList(), ours = ours))
    }

    @Test
    fun aLayerWithNoPlaceGoesUnderTheLowestLayerAndOverWhatIsUnderIt() {
        val sheets = listOf("r1", "r2", "m1")
        fun top(vararg nodes: TreeNode) = LayerTree.tree(LayerTree.whole(nodes.toList(), sheets)).map { it.first.id }
        fun node(id: String, sort: Int?, made: Int = 0) = TreeNode(id, group = false, sort = sort, made = made)
        assertEquals(listOf("a", "r1", "b", "c", "d", "r2", "m1"), top(node("a", 0), node("r1", 1), node("b", 2), node("r2", 3), node("m1", 4), node("c", null, 1), node("d", null, 2)))
        assertEquals(listOf("c", "r1", "m1"), top(node("r1", 0), node("m1", 1), node("c", null)), "over all when it is the only one")
        // A group counts by what is in it.
        val group = TreeNode("g", group = true, sort = 1)
        assertEquals(listOf("a", "g", "c", "m1"), top(node("a", 0), group, TreeNode("b", group = false, parent = "g", sort = 0), node("m1", 2), node("c", null)))
        assertEquals(listOf("a", "c", "g", "m1"), top(node("a", 0), group, TreeNode("r1", group = false, parent = "g", sort = 0), node("m1", 2), node("c", null)))
        // A basemap just added has no place, and gets none.
        assertEquals(null, LayerTree.whole(listOf(node("a", 0), node("c", null), node("m1", null)), sheets).single { it.id == "m1" }.sort)
        // Numbered again from 0 by a version that knew nothing of one list.
        assertEquals(listOf("b", "a", "r2", "r1", "m1"), LayerTree.tree(LayerTree.whole(listOf(node("b", 0), node("a", 1), node("r2", 0), node("r1", 3), node("m1", 1)), listOf("r2", "r1", "m1"))).map { it.first.id })
    }

    @Test
    fun theTeamsOrderPutsNoLayerUnderASheetItWasOver() {
        fun order(now: String, wanted: String) = LayerTree.reorder(now.map { it.toString() }, wanted.map { it.toString() }).joinToString("")
        assertEquals("cabR", order("abcR", "cab"), "one under all stays there")
        assertEquals("baRc", order("aRbc", "bac"), "a was over it")
        assertEquals("Rcba", order("Rabc", "cba"), "one over all too")
        assertEquals("aRbS", order("aRbS", "ab"))
        assertEquals("baRS", order("aRbS", "ba"))
        assertEquals("RS", order("RS", ""))
    }

    @Test
    fun whatIsDrawnIsSheetsWithRunsOfLayersBetween() {
        fun slots(vararg order: String) = LayerTree.slots(order.toList()) { it.startsWith("r") }.map { it.sheet ?: it.layers.joinToString("+", "[", "]") }
        assertEquals(listOf("[a+b]", "r1", "[c]", "r2", "r3"), slots("a", "b", "r1", "c", "r2", "r3"))
        assertEquals(listOf("[]", "r1", "[a]"), slots("r1", "a"))
        assertEquals(listOf("[]"), slots())
    }

    @Test
    fun asLittleAsCanBeIsTakenOutToPutInOrder() {
        fun gone(there: String, wanted: String) = there.map { it.toString() }.let { t -> (t - LayerTree.kept(t, wanted.map { it.toString() })).joinToString("") }
        assertEquals("", gone("abc", "abcd"))
        assertEquals("a", gone("abcd", "bcda"))
        assertEquals("x", gone("axb", "ab"))
        assertEquals("abc", gone("abc", ""))
    }
}
