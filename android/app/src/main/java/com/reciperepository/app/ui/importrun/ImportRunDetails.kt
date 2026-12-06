package com.reciperepository.app.ui.importrun

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.media.importer.ImportCapture
import com.reciperepository.app.media.importer.ImportChannelState
import com.reciperepository.app.media.importer.ImportRun

/**
 * The raw stages as templates/media_import_run.html lays them out: the caption,
 * transcript and OCR readings the cleaner and the draft model saw. No frame
 * images are kept, so a capture is its timestamp and text.
 */
@Composable
internal fun TechnicalDetails(run: ImportRun) {
    var expanded by rememberSaveable(run.id) { mutableStateOf(false) }
    Column {
        TextButton(onClick = { expanded = !expanded }) {
            Text(stringResource(R.string.importrun_technical_details))
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.importrun_technical_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.importrun_status_value, run.status.db),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CaptionStage(run)
                SpeechStage(run)
                OnScreenTextStage(run)
                CleanerStage(run)
                DraftStage(run)
            }
        }
    }
}

@Composable
private fun CaptionStage(run: ImportRun) {
    val state = run.captionDetailState()
    StageSection(
        number = 1,
        title = stringResource(R.string.importrun_stage_caption),
        state = state,
    ) {
        val details = run.details
        if (state == DetailState.Skipped) {
            MutedText(stringResource(R.string.importrun_not_selected))
        } else {
            if (details.durationSeconds != null) {
                MutedText(stringResource(R.string.importrun_duration, details.durationSeconds))
            }
            when {
                details.title.isNotEmpty() || details.description.isNotEmpty() -> {
                    if (details.title.isNotEmpty()) {
                        Text(text = details.title, style = MaterialTheme.typography.titleSmall)
                    }
                    if (details.description.isNotEmpty()) {
                        RawText(details.description)
                    }
                }

                run.caption.state == ImportChannelState.Waiting ->
                    MutedText(stringResource(R.string.importrun_waiting_metadata))

                else -> MutedText(stringResource(R.string.importrun_no_caption))
            }
        }
    }
}

@Composable
private fun SpeechStage(run: ImportRun) {
    val state = run.speechDetailState()
    StageSection(
        number = 2,
        title = stringResource(R.string.importrun_stage_audio),
        state = state,
    ) {
        val transcript = run.details.transcript
        when {
            state == DetailState.Skipped -> MutedText(stringResource(R.string.importrun_not_selected))
            transcript.isNotEmpty() -> RawText(transcript)
            run.speech.state == ImportChannelState.Waiting ->
                MutedText(stringResource(R.string.importrun_waiting_audio))

            else -> MutedText(stringResource(R.string.importrun_no_audio))
        }
    }
}

@Composable
private fun OnScreenTextStage(run: ImportRun) {
    val state = run.onScreenTextDetailState()
    StageSection(
        number = 3,
        title = stringResource(R.string.importrun_stage_ocr),
        state = state,
    ) {
        val captures = run.details.captures
        when {
            state == DetailState.Skipped -> MutedText(stringResource(R.string.importrun_not_selected))
            captures.isNotEmpty() -> for (capture in captures) CaptureRow(capture)
            run.onScreenText.state == ImportChannelState.Waiting ->
                MutedText(stringResource(R.string.importrun_waiting_frames))

            else -> MutedText(stringResource(R.string.importrun_no_ocr))
        }
    }
}

@Composable
private fun CaptureRow(capture: ImportCapture) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.importrun_capture_seconds, capture.seconds),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = capture.cleaned ?: stringResource(R.string.importrun_not_kept),
                style = MaterialTheme.typography.bodyMedium,
                color = if (capture.cleaned == null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
        RawText(capture.raw)
    }
}

@Composable
private fun CleanerStage(run: ImportRun) {
    StageSection(
        number = 4,
        title = stringResource(R.string.importrun_stage_cleaner),
        state = run.cleanerDetailState(),
    ) {
        val cleaned = run.details.cleanedRecipeText
        if (cleaned.isNotEmpty()) {
            RawText(cleaned)
        } else {
            MutedText(stringResource(R.string.importrun_waiting_cleaner))
        }
    }
}

@Composable
private fun DraftStage(run: ImportRun) {
    StageSection(
        number = 5,
        title = stringResource(R.string.importrun_stage_draft),
        state = run.draftDetailState(),
    ) {
        MutedText(
            stringResource(
                if (run.draftId != null) R.string.importrun_ready_copy else R.string.importrun_waiting_draft,
            ),
        )
    }
}

@Composable
private fun StageSection(
    number: Int,
    title: String,
    state: DetailState,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = number.toString(),
                    modifier = Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(state.labelRes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

@Composable
private fun RawText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MutedText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private val DetailState.labelRes: Int
    get() = when (this) {
        DetailState.Done -> R.string.importrun_detail_done
        DetailState.Waiting -> R.string.importrun_detail_waiting
        DetailState.Skipped -> R.string.importrun_detail_skipped
    }
