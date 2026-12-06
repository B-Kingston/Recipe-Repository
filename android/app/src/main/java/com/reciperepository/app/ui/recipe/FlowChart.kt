package com.reciperepository.app.ui.recipe

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.domain.ChartCell
import com.reciperepository.app.domain.ChartDetail
import com.reciperepository.app.domain.ChartLeaf
import com.reciperepository.app.domain.ChartView
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.TimerChip

/**
 * The cooking-flow view: ingredients run down the left column and each step is
 * a cell laid over the additions it uses. Tapping a cell focuses its
 * instruction, ingredients, and timer. Ported from the server's chart view.
 */
@Composable
internal fun FlowChartSection(
    chart: ChartView,
    onFocusStep: (Int) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionHeader(
            title = stringResource(R.string.recipe_chart_title),
            eyebrow = stringResource(R.string.recipe_cooking_flow),
        )
        Text(
            text = stringResource(R.string.recipe_chart_help),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (chart.stepCount == 0) {
            Text(
                text = stringResource(R.string.recipe_chart_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ChartGrid(chart = chart, onFocusStep = onFocusStep)
            if (chart.unlinked.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.recipe_chart_unlinked) +
                        " " + chart.unlinked.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val detail = chart.detail
            if (detail == null) {
                Text(
                    text = stringResource(R.string.recipe_chart_choose),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ChartDetailCard(
                    detail = detail,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onExit = onExit,
                )
            }
        }
    }
}

private val LeafColumnWidth = 184.dp
private val StepColumnWidth = 136.dp
private val MinRowHeight = 56.dp
private val CellGap = 4.dp
private val CellSideInset = 2.dp

/**
 * The server's `chart-table` grid: a fixed leaf column, one column per step, and
 * rows that grow to fit their leaves. A cell spans its step's rows; when the cell
 * itself needs more height than the span, the shortfall goes to its last row, as
 * CSS grid distributes it.
 */
@Composable
private fun ChartGrid(chart: ChartView, onFocusStep: (Int) -> Unit) {
    val region = stringResource(R.string.recipe_chart_region)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = region
                isTraversalGroup = true
            }
            .horizontalScroll(rememberScrollState()),
    ) {
        Layout(
            content = {
                chart.leaves.forEach { leaf -> ChartLeafLabel(leaf) }
                chart.cells.forEach { cell -> ChartCellItem(cell, onFocusStep) }
            },
        ) { measurables, _ ->
            val leafWidth = LeafColumnWidth.roundToPx()
            val stepWidth = StepColumnWidth.roundToPx()
            val sideInset = CellSideInset.roundToPx()
            val cellWidth = stepWidth - sideInset * 2
            val gap = CellGap.roundToPx()
            val rowCount = maxOf(
                chart.leaves.size,
                chart.cells.maxOfOrNull { it.row + it.span } ?: 0,
            )
            val rows = IntArray(rowCount) { MinRowHeight.roundToPx() }

            chart.leaves.forEachIndexed { index, leaf ->
                rows[leaf.row] = maxOf(rows[leaf.row], measurables[index].minIntrinsicHeight(leafWidth))
            }
            chart.cells.forEachIndexed { index, cell ->
                val cellHeight = measurables[chart.leaves.size + index]
                    .minIntrinsicHeight(cellWidth)
                val spanHeight = (cell.row until cell.row + cell.span).sumOf { rows[it] }
                // The cell keeps a gap below it, so that is part of what must fit.
                if (cellHeight + gap > spanHeight) {
                    rows[cell.row + cell.span - 1] += cellHeight + gap - spanHeight
                }
            }
            val width = leafWidth + stepWidth * chart.cells.size
            val height = rows.sum()
            layout(width, height) {
                val rowTops = IntArray(rowCount)
                var top = 0
                for (row in 0 until rowCount) {
                    rowTops[row] = top
                    top += rows[row]
                }
                chart.leaves.forEachIndexed { index, leaf ->
                    measurables[index]
                        .measure(Constraints.fixed(leafWidth, rows[leaf.row]))
                        .placeRelative(0, rowTops[leaf.row])
                }
                chart.cells.forEachIndexed { index, cell ->
                    val spanHeight = (cell.row until cell.row + cell.span).sumOf { rows[it] }
                    measurables[chart.leaves.size + index]
                        .measure(Constraints.fixed(cellWidth, spanHeight - gap))
                        .placeRelative(
                            leafWidth + stepWidth * index + sideInset,
                            rowTops[cell.row],
                        )
                }
            }
        }
    }
}

/** One ingredient line in the leaf column; the active line is a cobalt chip. */
@Composable
private fun ChartLeafLabel(leaf: ChartLeaf) {
    val shape = MaterialTheme.shapes.small
    val bar = MaterialTheme.colorScheme.primary
    val active = Modifier
        .clip(shape)
        .background(MaterialTheme.colorScheme.primaryContainer)
        .drawBehind { drawRect(bar, size = Size(4.dp.toPx(), size.height)) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (leaf.active) active else Modifier)
            .padding(start = if (leaf.active) 8.dp else 0.dp, end = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = leaf.label,
            style = MaterialTheme.typography.bodySmall,
            color = when {
                leaf.active -> MaterialTheme.colorScheme.onPrimaryContainer
                leaf.dimmed -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

/** One step cell; selected through TalkBack as a tab and described by its number. */
@Composable
private fun ChartCellItem(cell: ChartCell, onFocusStep: (Int) -> Unit) {
    val description = stringResource(R.string.recipe_chart_cell, cell.step, cell.label)
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .selectable(
                selected = cell.active,
                role = Role.Tab,
                onClick = { onFocusStep(cell.step) },
            )
            .semantics { contentDescription = description },
        shape = MaterialTheme.shapes.small,
        color = if (cell.active) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentColor = when {
            cell.active -> MaterialTheme.colorScheme.onPrimaryContainer
            cell.dimmed -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        },
    ) {
        Box(modifier = Modifier.padding(8.dp), contentAlignment = Alignment.Center) {
            Text(text = cell.label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ChartDetailCard(
    detail: ChartDetail,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExit: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.recipe_step, detail.step),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(text = detail.text, style = MaterialTheme.typography.bodyLarge)
            if (detail.additions.isNotEmpty()) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                            append(stringResource(R.string.recipe_add))
                        }
                        append(" ")
                        append(detail.additions.joinToString(" · "))
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            TimerChip(seconds = detail.timerSeconds)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(onClick = onPrevious, enabled = detail.hasPrevious) {
                    Text(stringResource(R.string.recipe_chart_back))
                }
                Button(onClick = onNext, enabled = detail.hasNext) {
                    Text(stringResource(R.string.recipe_chart_next))
                }
                TextButton(
                    onClick = onExit,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.recipe_chart_exit))
                }
            }
        }
    }
}
