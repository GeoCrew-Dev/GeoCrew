package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.Circled
import org.geocrew.core.project.Shapes.Xy

/** Features of [layer] of [project], by fid, to come up picked in the layer's table. */
data class PickedRows(val project: String, val layer: String, val fids: Set<Long>)

/**
 * What the ring drawn through [corners] (longitude, latitude) on the map takes
 * in of what shows there ([Circled]): the features of each shown layer, by fid,
 * in the layers' order; a layer with none is left out. [collections] are the
 * layers as layer.features gives them, so what a filter hides is not among them.
 */
internal fun circled(layers: List<JsonObject>, collections: Map<String, JsonObject>, corners: List<Pair<Double, Double>>): List<Pair<String, Set<Long>>> {
    val ring = Circled(corners.map { (x, y) -> Xy(x, y) })
    return layers.filter { it.said("visible") != "false" }.mapNotNull { l ->
        val name = l.said("name") ?: return@mapNotNull null
        val taken = (collections[name]?.get("features") as? JsonArray).orEmpty().mapNotNull { f ->
            val feature = f as? JsonObject
            val fid = (feature?.get("id") as? JsonPrimitive)?.longOrNull
            fid?.takeIf { ring.takes(feature?.get("geometry") as? JsonObject) }
        }
        (name to taken.toSet()).takeIf { taken.isNotEmpty() }
    }
}

private fun JsonObject.said(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** Which layer's to go on with, when a ring took in features of several: [found], as [circled] gives them. */
@Composable
internal fun CircledDialog(found: List<Pair<String, Set<Long>>>, onPick: (layer: String, fids: Set<Long>) -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.circle_which)) },
        text = {
            Column {
                for ((layer, fids) in found) {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text(layer) },
                        supportingContent = { Text(pluralStringResource(R.plurals.circle_count, fids.size, fids.size)) },
                        modifier = Modifier.clickable { onPick(layer, fids) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
