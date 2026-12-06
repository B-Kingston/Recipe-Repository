package com.reciperepository.app.ui.draft

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.domain.GeneratedStep
import com.reciperepository.app.domain.Ingredient
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.ui.components.EmptyState
import com.reciperepository.app.ui.components.IngredientRow
import com.reciperepository.app.ui.components.PlateGlyph
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.StepCard

internal const val TAG_DRAFT_INSTRUCTION = "draft-instruction"

/** The candidate frames from the video: one circular plate each, with its timestamp. */
@Composable
internal fun DraftPhotoPicker(
    title: String,
    candidates: List<DraftCandidate>,
    selected: Int?,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.draft_dish_photo))
        Text(
            text = stringResource(R.string.draft_dish_photo_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            candidates.forEach { candidate ->
                CandidateFrame(
                    title = title,
                    candidate = candidate,
                    selected = candidate.index == selected,
                    onSelect = onSelect,
                )
            }
        }
    }
}

@Composable
private fun CandidateFrame(
    title: String,
    candidate: DraftCandidate,
    selected: Boolean,
    onSelect: (Int) -> Unit,
) {
    val description = stringResource(
        R.string.draft_frame_description,
        candidate.index + 1,
        candidate.seconds,
    )
    Column(
        modifier = Modifier
            .width(96.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = { onSelect(candidate.index) },
            )
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            PlateGlyph(title = title, photo = candidate.photo, size = 88.dp)
            if (selected) {
                Surface(
                    modifier = Modifier.size(24.dp).align(Alignment.BottomEnd),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.padding(3.dp),
                    )
                }
            }
        }
        Text(
            text = stringResource(R.string.draft_frame_seconds, candidate.seconds),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Save recipe and Discard, the draft's two writes. */
@Composable
internal fun DraftActionRow(
    state: DraftUiState.Ready,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Button(onClick = onSave, enabled = state.idle()) {
            Text(
                stringResource(
                    if (state.work == DraftWork.Saving) R.string.draft_saving else R.string.draft_save,
                ),
            )
        }
        TextButton(
            onClick = onDiscard,
            enabled = state.idle(),
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) {
            Text(
                stringResource(
                    if (state.work == DraftWork.Discarding) R.string.draft_discarding else R.string.draft_discard,
                ),
            )
        }
    }
}

@Composable
internal fun DraftIngredients(ingredients: List<Ingredient>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.draft_ingredients))
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                ingredients.forEachIndexed { index, ingredient ->
                    IngredientRow(
                        text = ingredient.name,
                        quantity = ingredient.quantity,
                        unit = ingredient.unit,
                        optional = ingredient.optional,
                    )
                    if (index != ingredients.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DraftMethod(steps: List<GeneratedStep>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.draft_method))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            steps.forEachIndexed { index, step ->
                StepCard(
                    number = index + 1,
                    text = step.text,
                    ingredients = step.ingredients,
                )
            }
        }
    }
}

/**
 * The import's evidence, as the server's evidence panel reads it: the cleaned
 * recipe text the final model saw, then the raw channels it was reduced from,
 * each labelled as cleaner input only.
 */
@Composable
internal fun DraftEvidencePanel(evidence: MediaEvidence, onOpenSource: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val notes = evidence.warnings.size
    val title = if (notes == 0) {
        stringResource(R.string.draft_evidence_title)
    } else {
        stringResource(
            R.string.draft_evidence_title_notes,
            pluralStringResource(R.plurals.draft_evidence_notes, notes, notes),
        )
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .semantics(mergeDescendants = true) {}
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = null,
                )
            }
            if (expanded) {
                EvidenceBody(evidence = evidence, notes = notes, onOpenSource = onOpenSource)
            }
        }
    }
}

@Composable
private fun EvidenceBody(evidence: MediaEvidence, notes: Int, onOpenSource: (String) -> Unit) {
    Column(
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = evidence.durationSeconds?.let {
                stringResource(R.string.draft_evidence_intro_duration, it)
            } ?: stringResource(R.string.draft_evidence_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { onOpenSource(evidence.sourceUrl) }) {
            Text(stringResource(R.string.draft_evidence_open))
        }
        if (evidence.cleanedRecipeText.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.draft_evidence_cleaned),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = evidence.cleanedRecipeText,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (evidence.description.isNotEmpty()) {
            EvidenceDetails(stringResource(R.string.draft_evidence_description)) {
                Text(evidence.description, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (evidence.audioTranscript.isNotEmpty()) {
            EvidenceDetails(stringResource(R.string.draft_evidence_transcript)) {
                Text(evidence.audioTranscript, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (evidence.ocr.isNotEmpty()) {
            val count = evidence.ocr.size
            EvidenceDetails(pluralStringResource(R.plurals.draft_evidence_ocr, count, count)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    evidence.ocr.forEach { snippet ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(
                                    R.string.draft_frame_seconds,
                                    snippet.timestampSeconds,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = snippet.text,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
        if (notes > 0) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.draft_evidence_warnings),
                    style = MaterialTheme.typography.titleSmall,
                )
                evidence.warnings.forEach { warning ->
                    Text("• $warning", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun EvidenceDetails(title: String, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .semantics(mergeDescendants = true) {}
                .heightIn(min = 48.dp)
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
            )
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
            )
        }
        if (expanded) content()
    }
}

/** The alteration box: the server's 4000-character request, run as a background job. */
@Composable
internal fun DraftAlterPanel(
    state: DraftUiState.Ready,
    onInstructionChange: (String) -> Unit,
    onAlter: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.draft_alter_title))
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.alterError?.let { error -> AlterError(error, onOpenSettings) }
                OutlinedTextField(
                    value = state.instruction,
                    onValueChange = onInstructionChange,
                    modifier = Modifier.fillMaxWidth().testTag(TAG_DRAFT_INSTRUCTION),
                    enabled = state.idle(),
                    label = { Text(stringResource(R.string.draft_alter_label)) },
                    placeholder = { Text(stringResource(R.string.draft_alter_placeholder)) },
                    minLines = 3,
                )
                Text(
                    text = stringResource(R.string.draft_alter_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val altering = state.work == DraftWork.Altering
                if (altering) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Button(onClick = onAlter, enabled = state.idle()) {
                    Text(
                        stringResource(
                            if (altering) R.string.draft_altering else R.string.draft_alter_action,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AlterError(error: DraftAlterError, onOpenSettings: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = error.message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (error.needsSettings) {
                TextButton(onClick = onOpenSettings) {
                    Text(stringResource(R.string.draft_open_settings))
                }
            }
        }
    }
}

/** The server's draft_expired page: the draft expired, or was already saved. */
@Composable
internal fun DraftExpired(
    onAddRecipe: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(R.string.draft_expired_eyebrow),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        EmptyState(
            title = stringResource(R.string.draft_expired_title),
            message = stringResource(R.string.draft_expired_message),
            action = {
                Button(onClick = onAddRecipe) {
                    Text(stringResource(R.string.draft_expired_add))
                }
            },
        )
        TextButton(onClick = onBack) {
            Text(stringResource(R.string.draft_expired_back))
        }
    }
}
