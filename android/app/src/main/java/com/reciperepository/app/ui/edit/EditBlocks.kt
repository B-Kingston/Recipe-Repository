package com.reciperepository.app.ui.edit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.data.repo.BlockMove
import com.reciperepository.app.domain.Section

/** The row's overflow menu: reorder or delete one ingredient or step. */
@Composable
internal fun BlockMenu(
    name: String,
    section: Section,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMove: (BlockMove) -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val ingredient = section == Section.Ingredient
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.edit_more_actions, name),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (ingredient) R.string.edit_move_ingredient_up else R.string.edit_move_step_up,
                        ),
                    )
                },
                onClick = {
                    expanded = false
                    onMove(BlockMove.Up)
                },
                enabled = canMoveUp,
            )
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (ingredient) R.string.edit_move_ingredient_down else R.string.edit_move_step_down,
                        ),
                    )
                },
                onClick = {
                    expanded = false
                    onMove(BlockMove.Down)
                },
                enabled = canMoveDown,
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(
                            if (ingredient) R.string.edit_delete_ingredient else R.string.edit_delete_step,
                        ),
                        color = MaterialTheme.colorScheme.error,
                    )
                },
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}

/** The add panel at the foot of a section, replaced by the form once it opens. */
@Composable
internal fun AddBlockButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}

/** The inline form for one block: adding when [BlockEditor.isNew], else editing. */
@Composable
internal fun BlockForm(editor: BlockEditor, busy: Boolean, actions: EditActions) {
    val draft = editor.draft
    val ingredient = draft.section == Section.Ingredient
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ingredient) {
                OutlinedTextField(
                    value = draft.text,
                    onValueChange = { actions.onEditorChange(draft.copy(text = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_BLOCK_TEXT),
                    label = { Text(stringResource(R.string.edit_name_label)) },
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft.quantity,
                        onValueChange = { actions.onEditorChange(draft.copy(quantity = it)) },
                        modifier = Modifier.weight(1f).testTag(TAG_BLOCK_QUANTITY),
                        label = { Text(stringResource(R.string.edit_quantity_label)) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = draft.unit,
                        onValueChange = { actions.onEditorChange(draft.copy(unit = it)) },
                        modifier = Modifier.weight(1f).testTag(TAG_BLOCK_UNIT),
                        label = { Text(stringResource(R.string.edit_unit_label)) },
                        singleLine = true,
                    )
                }
                OptionalRow(
                    checked = draft.optional,
                    onChange = { actions.onEditorChange(draft.copy(optional = it)) },
                )
            } else {
                OutlinedTextField(
                    value = draft.text,
                    onValueChange = { actions.onEditorChange(draft.copy(text = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_BLOCK_TEXT),
                    label = { Text(stringResource(R.string.edit_step_label)) },
                    minLines = 3,
                )
                OutlinedTextField(
                    value = draft.stepIngredients,
                    onValueChange = { actions.onEditorChange(draft.copy(stepIngredients = it)) },
                    modifier = Modifier.fillMaxWidth().testTag(TAG_BLOCK_STEP_INGREDIENTS),
                    label = { Text(stringResource(R.string.edit_ingredients_used_label)) },
                    supportingText = { Text(stringResource(R.string.edit_ingredients_used_help)) },
                    placeholder = { Text(stringResource(R.string.edit_ingredients_used_placeholder)) },
                    minLines = 2,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = actions.onSaveBlock, enabled = !busy) {
                    Text(
                        when {
                            editor.isNew && ingredient -> stringResource(R.string.edit_add_ingredient)
                            editor.isNew -> stringResource(R.string.edit_add_step)
                            else -> stringResource(R.string.edit_save)
                        },
                    )
                }
                TextButton(onClick = actions.onCancelBlock, enabled = !busy) {
                    Text(stringResource(R.string.edit_cancel))
                }
            }
        }
    }
}

@Composable
private fun OptionalRow(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.edit_optional))
    }
}

internal const val TAG_BLOCK_TEXT = "edit-block-text"
internal const val TAG_BLOCK_QUANTITY = "edit-block-quantity"
internal const val TAG_BLOCK_UNIT = "edit-block-unit"
internal const val TAG_BLOCK_STEP_INGREDIENTS = "edit-block-step-ingredients"
