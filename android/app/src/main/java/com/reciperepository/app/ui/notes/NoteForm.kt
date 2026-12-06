package com.reciperepository.app.ui.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.data.repo.MAX_NOTE_CHARS
import com.reciperepository.app.data.repo.VersionSummary
import com.reciperepository.app.domain.charCount
import coil3.compose.AsyncImage

/** The add or inline edit form: note text, photo on a new note, and what it is about. */
@Composable
internal fun NoteForm(
    draft: NoteDraft,
    versions: List<VersionSummary>,
    busy: Boolean,
    isNew: Boolean,
    actions: NotesActions,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = draft.body,
                onValueChange = { text ->
                    actions.onDraftChange(draft.copy(body = text.takeChars(MAX_NOTE_CHARS)))
                },
                modifier = Modifier.fillMaxWidth().testTag(TAG_NOTE_BODY),
                label = { Text(stringResource(R.string.notes_body_label)) },
                placeholder = { Text(stringResource(R.string.notes_body_placeholder)) },
                minLines = 4,
            )
            if (isNew) {
                PhotoField(photo = draft.photo, actions = actions)
            }
            AboutField(
                versions = versions,
                selected = draft.about,
                onSelect = { actions.onDraftChange(draft.copy(about = it)) },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(onClick = actions.onSaveDraft, enabled = !busy) {
                    Text(
                        stringResource(
                            if (isNew) R.string.notes_add else R.string.notes_save,
                        ),
                    )
                }
                TextButton(onClick = actions.onCancelDraft, enabled = !busy) {
                    Text(stringResource(R.string.notes_cancel))
                }
                draft.noteId?.let { noteId ->
                    TextButton(
                        onClick = { actions.onDelete(noteId) },
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(stringResource(R.string.notes_delete_note))
                    }
                }
            }
        }
    }
}

@Composable
private fun PhotoField(photo: ByteArray?, actions: NotesActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.notes_photo_label),
            style = MaterialTheme.typography.labelLarge,
        )
        if (photo == null) {
            OutlinedButton(onClick = actions.onChoosePhoto) {
                Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null)
                Text(
                    text = stringResource(R.string.notes_choose_photo),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        } else {
            AsyncImage(
                model = photo,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .clip(MaterialTheme.shapes.medium),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(onClick = actions.onChoosePhoto) {
                    Text(stringResource(R.string.notes_change_photo))
                }
                TextButton(onClick = actions.onRemovePhoto) {
                    Text(stringResource(R.string.notes_remove_photo))
                }
            }
        }
    }
}

@Composable
private fun AboutField(
    versions: List<VersionSummary>,
    selected: Long?,
    onSelect: (Long?) -> Unit,
) {
    val options = aboutOptions(versions, selected)
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.version == selected }?.label ?: options.first().label
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.notes_about_label),
            style = MaterialTheme.typography.labelLarge,
        )
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth().testTag(TAG_NOTE_ABOUT),
            ) {
                Text(
                    text = selectedLabel,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        onClick = {
                            expanded = false
                            onSelect(option.version)
                        },
                        trailingIcon = {
                            if (option.version == selected) {
                                Icon(Icons.Filled.Check, contentDescription = null)
                            }
                        },
                    )
                }
            }
        }
    }
}

/** The "about" wording on a note, with a version deleted since its note was kept. */
@Composable
internal fun aboutText(versions: List<VersionSummary>, version: Long?): String {
    if (version == null) return stringResource(R.string.notes_about_whole)
    val row = versions.firstOrNull { it.version == version }
    return if (row == null) {
        stringResource(R.string.notes_about_deleted_sentence, version)
    } else {
        stringResource(R.string.notes_about_sentence, version, row.label)
    }
}

private data class AboutOption(val version: Long?, val label: String)

@Composable
private fun aboutOptions(versions: List<VersionSummary>, selected: Long?): List<AboutOption> {
    val options = mutableListOf(AboutOption(null, stringResource(R.string.notes_about_whole_option)))
    versions.forEachIndexed { index, row ->
        options += AboutOption(
            version = row.version,
            label = if (index == 0) {
                stringResource(R.string.notes_about_current, row.version, row.label)
            } else {
                stringResource(
                    R.string.notes_about_version,
                    row.version,
                    row.label,
                    row.createdDisplay,
                )
            },
        )
    }
    if (selected != null && versions.none { it.version == selected }) {
        options += AboutOption(selected, stringResource(R.string.notes_about_deleted, selected))
    }
    return options
}

internal const val TAG_NOTE_BODY = "note-body"
internal const val TAG_NOTE_ABOUT = "note-about"

/** At most [max] characters, as the server counts them; never splits a surrogate pair. */
private fun String.takeChars(max: Int): String =
    if (charCount() <= max) this else substring(0, offsetByCodePoints(0, max))
