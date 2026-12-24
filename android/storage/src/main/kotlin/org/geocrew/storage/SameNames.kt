package org.geocrew.storage

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote

/**
 * Points of one layer that two members or more gave the same name: each phone
 * numbers its own from D001 on. Lines and areas are named after what they are
 * (a unit, a road), so theirs may well be the same, and so may points called
 * by what they are, without a number ("well"). One whose collector this
 * phone was not told of counts for nobody. Nothing is renamed: whose name
 * stays is for them to settle.
 */
internal object SameNames {
    /** How many names there are that members share, [me] being this phone's member: a point not sent yet is theirs. */
    fun count(project: Project, me: String): Int = layers(project, me).sumOf { l -> project.data { ds -> rows(ds, "SELECT COUNT(*) AS n FROM (${l.shared})").first()["n"]?.toIntOrNull() ?: 0 } }

    /**
     * The names members share, at most [MOST] of them, by layer, each with its points: whose each is, as
     * [members] calls them, [me] being this phone's member. count tells how many there are in all.
     */
    fun list(project: Project, me: String, members: Map<String, String>): JsonObject {
        var left = MOST
        return buildJsonObject {
            put("count", count(project, me))
            putJsonArray("names") {
                for (l in layers(project, me)) {
                    if (left <= 0) break
                    val found = project.data { ds ->
                        rows(ds, "SELECT feature AS at, called, collector FROM (${l.named}) WHERE called IN (${l.shared} ORDER BY called LIMIT $left) ORDER BY called, feature")
                    }.groupBy { it["called"].orEmpty() }
                    left -= found.size
                    for ((name, points) in found) addJsonObject {
                        put("layer", l.layer)
                        put("name", name)
                        putJsonArray("features") {
                            for (p in points) addJsonObject {
                                put("fid", p["at"]?.toLongOrNull())
                                when (val who = p["collector"]) {
                                    null -> {}
                                    me -> put("mine", true)
                                    // Not told who is in the team yet: nobody is said to have left it.
                                    else -> members[who].let { if (it != null) put("collector", it) else if (members.isNotEmpty()) put("left", true) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // A layer to look through: [named] are its points with a name, and whose; [shared] the names more than one member gave.
    private class Named(val layer: String, val named: String) {
        val shared = "SELECT called FROM ($named) GROUP BY called HAVING COUNT(DISTINCT collector) > 1"
    }

    private fun layers(project: Project, me: String): List<Named> {
        // Without a team, or from before the phone kept who collected each, there is nobody to tell apart.
        val table = ProjectFormat.ROWS_TABLE
        if (project.data { ds -> rows(ds, "SELECT name FROM pragma_table_info(${quote(table)}) WHERE name = 'owner'") }.isEmpty()) return emptyList()
        return project.layers.filter { it.geometry.orEmpty().uppercase().contains("POINT") }.mapNotNull { layer ->
            val field = Kml.nameField(layer, project.target(layer.name).store.fields.map { it.name }) ?: return@mapNotNull null
            val name = "TRIM(t.${identifier(field)})"
            Named(
                layer.name,
                "SELECT (r.fid + 0) AS feature, $name AS called, CASE WHEN r.owner <> '' THEN r.owner WHEN r.seq = 0 THEN ${quote(me)} END AS collector " +
                    "FROM $table r JOIN ${identifier(layer.name)} t ON t.fid = r.fid WHERE r.layer_id = ${quote(layer.id)} AND $name GLOB '*[0-9]*'",
            )
        }
    }

    private const val MOST = 200
}
