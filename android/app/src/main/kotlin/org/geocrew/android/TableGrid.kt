package org.geocrew.android

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import org.geocrew.core.project.TableLines
import org.geocrew.core.project.TableLook
import org.geocrew.core.project.TableTotal

/** A column as the grid shows it: its [place] among the layer's, what its head says, how wide it is, whether it stays at the left, and its [turn] of the [turns] there are in the sorting (0 for none) and which way. */
internal data class GridColumn(val place: Int, val name: String, val width: Dp, val pinned: Boolean, val turn: Int = 0, val ascending: Boolean = true, val turns: Int = 0)

/** What there is under a heading or under the table: the sums and means of its rows, by the columns' places; none for a column whose numbers do not add up. */
internal typealias GridTotals = List<TableTotal?>

/**
 * [layout]'s columns as the grid shows them in a page [page] wide: those
 * pinned first, those hidden left out, each as wide as the user made it or
 * else as [natural] has it; a table narrower than the page gives its last
 * column the rest.
 */
internal fun gridColumns(names: List<String>, natural: List<Dp>, look: TableLook, page: Dp): List<GridColumn> {
    val sorts = look.sorts.filter { it.column in names }
    val columns = look.places(names).map { i ->
        val turn = sorts.indexOfFirst { it.column == names[i] }
        GridColumn(i, names[i], look.widths[names[i]]?.dp ?: natural[i], names[i] in look.pinned, turn + 1, sorts.getOrNull(turn)?.ascending != false, sorts.size)
    }
    val spare = page - columns.fold(0.dp) { sum, c -> sum + c.width }
    return if (spare > 0.dp && columns.isNotEmpty()) columns.dropLast(1) + columns.last().let { it.copy(width = it.width + spare) } else columns
}

/**
 * How far the pinned columns are moved to stay in sight, the rest scrolled by
 * [scrolled]: with it, save that together they may not take more than [most]
 * of the page, or nothing of the others would be seen; what is beyond that
 * goes out at the left. All in pixels.
 */
internal fun pinnedShift(scrolled: Int, pinned: Float, most: Float): Float = (scrolled - (pinned - most).coerceAtLeast(0f)).coerceAtLeast(0f)

/**
 * A table's head, rows and sums. Only the rows in sight are made; [lines] says
 * what each line of it is ([TableLines.lines]) and [cells] what a row has.
 * A tap on a head sorts ([onSort]), a long press opens its menu ([menu]), and
 * its right edge can be dragged ([onWidth], told when it is let go). [picked]
 * rows are marked. With [cellTap], a tap is on a cell and null for one that
 * takes none; without, it is on the row ([onRow], [onHold]). Another [order]
 * is shown from its first line, not from where the row that stood on top went.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TableGrid(
    columns: (page: Dp) -> List<GridColumn>,
    table: TableLines,
    order: Any,
    lines: IntArray,
    cells: (row: Int) -> List<String>,
    fid: (row: Int) -> Long,
    picked: Set<Long>,
    grouped: String?,
    closed: Set<String>,
    totals: GridTotals?,
    groupTotals: List<GridTotals>,
    onGroup: (String) -> Unit,
    onSort: (GridColumn) -> Unit,
    onWidth: (GridColumn, Int) -> Unit,
    menu: (GridColumn) -> List<MoreItem?>,
    cellTap: ((row: Int, column: Int) -> (() -> Unit)?)?,
    onRow: (Int) -> Unit,
    onHold: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val page = maxWidth
        // The column being dragged and how wide it is by now.
        var dragged by remember { mutableStateOf<Pair<Int, Dp>?>(null) }
        val shown = columns(page).map { c -> dragged?.takeIf { it.first == c.place }?.let { c.copy(width = it.second) } ?: c }
        val scroll = rememberScrollState()
        val list = rememberLazyListState()
        var ordered by remember { mutableStateOf(order) }
        LaunchedEffect(order) {
            if (order != ordered) list.scrollToItem(0)
            ordered = order
        }
        val width = shown.fold(0.dp) { sum, c -> sum + c.width }
        val pin = Pin(scroll, shown.filter { it.pinned }.fold(0.dp) { sum, c -> sum + c.width }, page)
        Column(Modifier.fillMaxHeight().horizontalScroll(scroll)) {
            Cells(shown, pin, MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.width(width).height(IntrinsicSize.Min)) { c ->
                Head(
                    c, onSort = { onSort(c) }, menu = { menu(c) },
                    onDrag = { by -> dragged = c.place to ((dragged?.takeIf { it.first == c.place }?.second ?: c.width) + by).coerceIn(TableLook.WIDTHS.first.dp, TableLook.WIDTHS.last.dp) },
                    onDragged = {
                        dragged?.let { (_, w) -> onWidth(c, w.value.toInt()) }
                        dragged = null
                    },
                )
            }
            LazyColumn(Modifier.width(width).weight(1f), state = list) {
                items(
                    count = lines.size,
                    key = { at -> lines[at].let { if (it >= 0) fid(table.rows[it]) else "group $it" } },
                    contentType = { at -> if (lines[at] >= 0) 0 else 1 },
                ) { at ->
                    val line = lines[at]
                    val group = -1 - line
                    if (line >= 0) {
                        val row = table.rows[line]
                        val here = cells(row)
                        val marked = fid(row) in picked
                        val background = if (marked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
                        val whole = if (cellTap != null) Modifier else Modifier.combinedClickable(onLongClick = { onHold(row) }, onClick = { onRow(row) })
                            .then(if (marked) Modifier.background(background).semantics { selected = true } else Modifier)
                        Cells(shown, pin, background, Modifier.width(width).then(whole)) { c ->
                            val tap = cellTap?.invoke(row, c.place)
                            Text(
                                here[c.place],
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.width(c.width).then(if (tap != null) Modifier.clickable(onClick = tap) else Modifier).padding(horizontal = 12.dp, vertical = 14.dp),
                            )
                        }
                    } else if (group < table.groups.size) {
                        val g = table.groups[group]
                        GroupHead(grouped.orEmpty(), g, open = g.text !in closed, page, scroll, Modifier.width(width).clickable { onGroup(g.text) })
                    } else {
                        groupTotals.getOrNull(group - table.groups.size)?.let { Totals(shown, pin, it, MaterialTheme.colorScheme.surfaceContainerLow, width) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            totals?.let {
                HorizontalDivider()
                Totals(shown, pin, it, MaterialTheme.colorScheme.surfaceContainerHigh, width)
            }
        }
    }
}

// What keeps the pinned columns in sight: how far the table is scrolled, how wide they are, and the page.
private class Pin(val scroll: ScrollState, val width: Dp, val page: Dp)

// How much of the page the pinned columns may take.
private const val PINNED_SHARE = 0.6f

// One line of the table: its pinned cells together, over the others, which scroll away under them.
@Composable
private fun Cells(columns: List<GridColumn>, pin: Pin, background: Color, modifier: Modifier, cell: @Composable (GridColumn) -> Unit) {
    Row(modifier.background(background)) {
        val stay = columns.filter { it.pinned }
        if (stay.isNotEmpty()) {
            val (width, most) = with(LocalDensity.current) { pin.width.toPx() to (pin.page * PINNED_SHARE).toPx() }
            Row(Modifier.zIndex(1f).graphicsLayer { translationX = pinnedShift(pin.scroll.value, width, most) }.background(background).height(IntrinsicSize.Min)) {
                for (c in stay) cell(c)
                Box(Modifier.width(0.dp).fillMaxHeight()) { VerticalDivider(color = MaterialTheme.colorScheme.outline) }
            }
        }
        for (c in columns) if (!c.pinned) cell(c)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Head(c: GridColumn, onSort: () -> Unit, menu: () -> List<MoreItem?>, onDrag: (Dp) -> Unit, onDragged: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.width(c.width).fillMaxHeight()) {
        Row(
            Modifier.width(c.width).fillMaxHeight()
                .combinedClickable(onLongClickLabel = stringResource(R.string.table_column_menu), onLongClick = { open = true }, onClick = onSort)
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                c.name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (c.turn > 0) {
                Icon(
                    if (c.ascending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                    stringResource(if (c.ascending) R.string.sorted_up else R.string.sorted_down),
                    modifier = Modifier.padding(start = 4.dp).size(16.dp),
                )
                // Which it goes by first, where there are several.
                if (c.turns > 1) Text(c.turn.toString(), style = MaterialTheme.typography.labelSmall)
            }
        }
        // Its right edge, for a finger to take hold of: wider than the line that shows where it is.
        val drag by rememberUpdatedState(onDrag)
        val dragged by rememberUpdatedState(onDragged)
        val sort by rememberUpdatedState(onSort)
        Box(
            Modifier.align(Alignment.CenterEnd).width(20.dp).fillMaxHeight().pointerInput(c.place) {
                // Not dragged, it is the head's edge.
                detectTapGestures(onLongPress = { open = true }, onTap = { sort() })
            }.pointerInput(c.place) {
                detectHorizontalDragGestures(onDragEnd = { dragged() }, onDragCancel = { dragged() }) { change, by ->
                    change.consume()
                    drag(by.toDp())
                }
            },
            contentAlignment = Alignment.CenterEnd,
        ) { VerticalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { MoreItems(menu()) { open = false } }
    }
}

// A group's heading, which stays in sight however far the table is scrolled: what is in the column, and how many rows have it.
@Composable
private fun GroupHead(column: String, g: TableLines.Group, open: Boolean, page: Dp, scroll: ScrollState, modifier: Modifier) {
    val state = stringResource(if (open) R.string.table_group_open else R.string.table_group_closed)
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainer).semantics { stateDescription = state }) {
        Row(Modifier.width(page).graphicsLayer { translationX = scroll.value.toFloat() }.padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ExpandMore, null, Modifier.size(20.dp).rotate(if (open) 0f else -90f))
            Text(
                stringResource(R.string.table_group_head, column, g.text.ifEmpty { stringResource(R.string.table_group_none) }), Modifier.padding(start = 8.dp).weight(1f, fill = false),
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(pluralStringResource(R.plurals.table_group_rows, g.size, g.size), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// Under each column of numbers its sum, and its mean under that.
@Composable
private fun Totals(columns: List<GridColumn>, pin: Pin, totals: GridTotals, background: Color, width: Dp) {
    Cells(columns, pin, background, Modifier.width(width)) { c ->
        val t = totals.getOrNull(c.place)
        Column(Modifier.width(c.width).padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (t != null) for ((label, value) in listOf(R.string.table_sum to t.sum, R.string.table_mean to t.mean)) {
                Text(stringResource(label, value), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
