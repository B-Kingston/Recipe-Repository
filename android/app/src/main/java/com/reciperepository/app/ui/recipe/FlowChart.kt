package com.reciperepository.app.ui.recipe

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.domain.ChartDetail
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

@Composable
private fun ChartGrid(chart: ChartView, onFocusStep: (Int) -> Unit) {
    val rowHeight = 56.dp
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column(modifier = Modifier.width(184.dp)) {
            chart.leaves.forEach { leaf ->
                Box(
                    modifier = Modifier.height(rowHeight).padding(end = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = leaf.label,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (leaf.active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.alpha(if (leaf.dimmed) 0.45f else 1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        chart.cells.forEach { cell ->
            Column(modifier = Modifier.width(136.dp).padding(horizontal = 2.dp)) {
                Spacer(Modifier.height(rowHeight * cell.row))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rowHeight * cell.span)
                        .padding(bottom = 4.dp)
                        .clickable { onFocusStep(cell.step) }
                        .alpha(if (cell.dimmed) 0.45f else 1f),
                    shape = MaterialTheme.shapes.small,
                    color = if (cell.active) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    contentColor = if (cell.active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                ) {
                    Box(
                        modifier = Modifier.padding(8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = cell.label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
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
