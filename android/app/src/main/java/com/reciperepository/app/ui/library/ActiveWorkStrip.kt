package com.reciperepository.app.ui.library

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.ai.flow.AiJobStatus
import com.reciperepository.app.media.importer.ImportStage
import com.reciperepository.app.media.importer.ImportStatus
import com.reciperepository.app.ui.theme.RecipeTheme
import com.reciperepository.app.work.ActiveItem
import com.reciperepository.app.work.copyRes
import com.reciperepository.app.work.progressPercent

/**
 * The library's strip of background work: what is running and what landed
 * unseen. A running item opens its screen; a finished one offers Review or
 * Open and can be dismissed.
 */
@Composable
internal fun ActiveWorkStrip(
    items: List<ActiveItem>,
    onOpen: (ActiveItem) -> Unit,
    onDismiss: (ActiveItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            items.forEach { item -> ActiveWorkRow(item, onOpen, onDismiss) }
        }
    }
}

@Composable
private fun ActiveWorkRow(
    item: ActiveItem,
    onOpen: (ActiveItem) -> Unit,
    onDismiss: (ActiveItem) -> Unit,
) {
    val title: String
    val detail: String?
    val action: String?
    when (item) {
        is ActiveItem.Generation -> when (item.status) {
            AiJobStatus.Pending -> {
                title = stringResource(R.string.work_generation_running)
                detail = null
                action = null
            }
            AiJobStatus.Done -> {
                title = stringResource(R.string.work_ready_title)
                detail = null
                action = stringResource(R.string.work_review)
            }
            AiJobStatus.Failed, AiJobStatus.NeedsSettings -> {
                title = stringResource(R.string.work_generation_stopped)
                detail = item.error
                action = stringResource(R.string.work_open)
            }
        }
        is ActiveItem.Import -> when (item.status) {
            ImportStatus.Running -> {
                title = stringResource(R.string.work_importing)
                detail = stringResource(item.stage.copyRes)
                action = null
            }
            ImportStatus.Done -> {
                title = stringResource(R.string.work_ready_title)
                detail = null
                action = stringResource(R.string.work_review)
            }
            ImportStatus.Failed -> {
                title = stringResource(R.string.work_import_stopped)
                detail = item.error
                action = stringResource(R.string.work_open)
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable { onOpen(item) }
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WorkIndicator(item)
        Column(
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            if (detail != null) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (action != null) {
            TextButton(onClick = { onOpen(item) }) { Text(action) }
        }
        if (item.finished) {
            IconButton(onClick = { onDismiss(item) }) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.work_dismiss),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun WorkIndicator(item: ActiveItem) {
    when {
        item.finished -> Icon(
            imageVector = if (item.failed) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = if (item.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp),
        )
        item is ActiveItem.Import -> CircularWavyProgressIndicator(
            progress = { item.stage.progressPercent / 100f },
            modifier = Modifier.size(28.dp),
        )
        else -> CircularWavyProgressIndicator(modifier = Modifier.size(28.dp))
    }
}

private val previewWork = listOf(
    ActiveItem.Import(
        runId = "run",
        status = ImportStatus.Running,
        stage = ImportStage.Extract,
        draftId = null,
        error = "",
        createdAt = "2026-12-06T09:00:00.000000Z",
        updatedAt = "2026-12-06T09:00:30.000000Z",
    ),
    ActiveItem.Generation(
        jobId = "job",
        status = AiJobStatus.Done,
        draftId = "draft",
        error = "",
        createdAt = "2026-12-06T08:59:00.000000Z",
    ),
)

@Preview(name = "Active work light", showBackground = true, widthDp = 411)
@Preview(
    name = "Active work dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
)
@Composable
private fun ActiveWorkStripPreview() {
    RecipeTheme(dynamicColor = false) {
        ActiveWorkStrip(
            items = previewWork,
            onOpen = {},
            onDismiss = {},
            modifier = Modifier.padding(16.dp),
        )
    }
}
