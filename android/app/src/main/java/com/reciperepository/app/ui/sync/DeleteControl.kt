package com.reciperepository.app.ui.sync

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.sync.DeleteScope
import kotlin.math.roundToInt
import java.util.Locale

/**
 * The cloud Delete control sheet: a three-stop slider pill, the line
 * explaining what happens on each side, and a centred confirm pill. The
 * parent only composes this while the sheet is open, so each open starts at
 * stop 1.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DeleteControlSheet(
    guard: Boolean,
    busy: Boolean,
    onConfirm: (DeleteScope) -> Unit,
    onOpenPassphrase: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val stopLabels = listOf(
        stringResource(R.string.sync_delete_stop_1),
        stringResource(R.string.sync_delete_stop_2),
        stringResource(R.string.sync_delete_stop_3),
    )
    val shortLabels = listOf(
        stringResource(R.string.sync_delete_stop_1_short),
        stringResource(R.string.sync_delete_stop_2_short),
        stringResource(R.string.sync_delete_stop_3_short),
    )
    val confirmLabels = listOf(
        stringResource(R.string.sync_delete_confirm_1),
        stringResource(R.string.sync_delete_confirm_2),
        stringResource(R.string.sync_delete_confirm_3),
    )
    val lines = listOf(
        stringResource(R.string.sync_delete_line_1),
        stringResource(R.string.sync_delete_line_2),
        stringResource(R.string.sync_delete_line_3),
    )
    var stop by remember { mutableIntStateOf(0) }
    val selectedWord = stringResource(R.string.sync_delete_selected)
    val notSelectedWord = stringResource(R.string.sync_delete_not_selected)
    val semanticsFormat = stringResource(R.string.sync_delete_stop_semantics)
    val descriptions = stopLabels.mapIndexed { index, label ->
        String.format(
            Locale.ROOT,
            semanticsFormat,
            label,
            if (index == stop) selectedWord else notSelectedWord,
            index + 1,
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.sync_delete_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            ThreeStopSlider(
                selected = stop,
                labels = shortLabels,
                descriptions = descriptions,
                onSelect = { stop = it },
                modifier = Modifier.testTag("delete-slider"),
            )
            val stopGuard = stop == 1 && guard
            Text(
                text = if (stopGuard) stringResource(R.string.sync_delete_guard) else lines[stop],
                style = MaterialTheme.typography.bodyMedium,
                color = if (stopGuard) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (stopGuard) {
                TextButton(
                    onClick = onOpenPassphrase,
                    modifier = Modifier.testTag("delete-passphrase-link"),
                ) {
                    Text(stringResource(R.string.sync_delete_passphrase_link))
                }
            }
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val scope = when (stop) {
                    0 -> DeleteScope.Cloud
                    1 -> DeleteScope.Local
                    else -> DeleteScope.All
                }
                val colors = when (stop) {
                    0 -> ButtonDefaults.buttonColors()
                    1 -> ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    else -> ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                }
                Button(
                    onClick = { onConfirm(scope) },
                    enabled = !busy && !stopGuard,
                    colors = colors,
                    modifier = Modifier.testTag("delete-confirm"),
                ) {
                    if (busy) {
                        LoadingIndicator(Modifier.size(20.dp))
                    } else {
                        Text(confirmLabels[stop])
                    }
                }
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(stringResource(R.string.sync_delete_cancel))
            }
            Text(
                text = stringResource(R.string.sync_delete_other_devices) + " " +
                    stringResource(R.string.sync_delete_library_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * The custom slider pill: three labelled stops, a thumb that springs between
 * them, drag or tap to move, a haptic tick on each stop, and radio-group
 * semantics ("Unlink and delete cloud, selected, 1 of 3").
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ThreeStopSlider(
    selected: Int,
    labels: List<String>,
    descriptions: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val currentSelected = rememberUpdatedState(selected)
    val currentOnSelect = rememberUpdatedState(onSelect)
    val currentHaptic = rememberUpdatedState(haptic)

    fun selectStop(index: Int) {
        val clamped = index.coerceIn(0, labels.lastIndex)
        if (clamped == currentSelected.value) return
        currentHaptic.value.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        currentOnSelect.value(clamped)
    }

    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val thumbColor = when (selected) {
        1 -> MaterialTheme.colorScheme.errorContainer
        2 -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val selectedLabelColor = when (selected) {
        1 -> MaterialTheme.colorScheme.onErrorContainer
        2 -> MaterialTheme.colorScheme.onError
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    val animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Dp>()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(trackColor)
            .selectableGroup(),
    ) {
        val innerWidth = maxWidth - 8.dp
        val itemWidth = innerWidth / labels.size
        val itemWidthPx = with(LocalDensity.current) { itemWidth.toPx() }.coerceAtLeast(1f)
        val thumbX by animateDpAsState(
            targetValue = itemWidth * selected,
            animationSpec = animationSpec,
            label = "delete-slider-thumb",
        )

        Box(modifier = Modifier.matchParentSize()) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .offset(x = thumbX)
                        .width(itemWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(thumbColor),
                )
            }
        }

        androidx.compose.foundation.layout.Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .pointerInput(itemWidthPx) {
                    var dragX = 0f
                    detectDragGestures(
                        onDragStart = { offset -> dragX = offset.x - 4.dp.toPx() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragX += dragAmount.x
                            selectStop((dragX / itemWidthPx).roundToInt())
                        },
                        onDragEnd = {
                            selectStop((dragX / itemWidthPx).roundToInt())
                        },
                    )
                }
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val isSelected = selected == index
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { selectStop(index) },
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = descriptions.getOrElse(index) { label }
                        }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                        color = when {
                            isSelected -> selectedLabelColor
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}
