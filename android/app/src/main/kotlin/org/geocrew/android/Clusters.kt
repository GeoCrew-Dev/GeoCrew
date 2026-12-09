package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BubbleChart
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_CLUSTER_METRES
import org.geocrew.storage.MAX_CLUSTER_POINTS
import org.geocrew.storage.Workspace

/** How near points must lie to be clustered, as typed, in metres: more than 0, at most [MAX_CLUSTER_METRES]; null for anything else. */
fun clusterMetres(text: String): Double? = Numbers.double(text)?.takeIf { it > 0 && it <= MAX_CLUSTER_METRES }

/** How many points a cluster's core needs, as typed: 1 to [MAX_CLUSTER_POINTS]; null for anything else. */
fun clusterLeast(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it in 1..MAX_CLUSTER_POINTS }

/** What the user is told when clustering points failed with [code]. */
fun clusterProblem(code: String?): Int = when (code) {
    "unsaved" -> R.string.clip_unsaved
    Workspace.NOTHING_TO_SIMPLIFY -> R.string.thin_nothing
    else -> R.string.cluster_failed
}

/**
 * Clustering points (the tool 点聚类 under 分析): the point layer, how near
 * points must lie, how many a cluster's core needs and the new layer's name.
 * Made with the action layer.cluster, its field named in the app's language;
 * [onDone] gets the project as it is then, the new layer's name and how many
 * clusters there are.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClusterDialog(
    graph: AppGraph,
    layers: List<String>,
    onDismiss: () -> Unit,
    onDone: (about: JsonObject, name: String, clusters: Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var near by remember { mutableStateOf("100") }
    var leastText by remember { mutableStateOf("3") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = clusterMetres(near)
    val least = clusterLeast(leastText)
    val name = typedName ?: stringResource(R.string.cluster_name, layer.orEmpty())
    val valid = layer != null && metres != null && least != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.BubbleChart, null) },
        title = { Text(stringResource(R.string.tool_cluster)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val m = metres ?: return@make
                    val n = least ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            Workspace.CLUSTER,
                            buildJsonObject {
                                put("layer", l)
                                put("metres", m)
                                put("least", n)
                                put("name", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        when (made) {
                            is Outcome.Done -> {
                                val about = made.output.jsonObject
                                onDone(about, name.trim(), (about["clusters"] as? JsonPrimitive)?.intOrNull ?: 0)
                            }
                            is Outcome.Failed -> problem = clusterProblem(made.code)
                            else -> problem = R.string.cluster_failed
                        }
                    }
                },
            ) { Text(stringResource(R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) {
                    Text(stringResource(R.string.thin_no_layers))
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) {
                            FilterChip(
                                selected = l == layer,
                                onClick = { layer = l; problem = null },
                                label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = near,
                        onValueChange = { near = it; problem = null },
                        label = { Text(stringResource(R.string.cluster_metres)) },
                        singleLine = true,
                        isError = metres == null,
                        supportingText = { if (metres == null) Text(stringResource(R.string.thin_metres_wrong, MAX_CLUSTER_METRES.toInt())) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = leastText,
                        onValueChange = { leastText = it; problem = null },
                        label = { Text(stringResource(R.string.cluster_least)) },
                        singleLine = true,
                        isError = least == null,
                        supportingText = { if (least == null) Text(stringResource(R.string.cluster_least_wrong, MAX_CLUSTER_POINTS)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { typedName = it },
                        label = { Text(stringResource(R.string.buffer_layer_name)) },
                        singleLine = true,
                        isError = name.isBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.cluster_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
