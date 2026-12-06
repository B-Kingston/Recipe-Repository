package com.reciperepository.app.ui.recipe

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.reciperepository.app.R
import com.reciperepository.app.search.Folder
import com.reciperepository.app.search.Shelf
import com.reciperepository.app.ui.components.IngredientRow
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.StepCard

@Composable
internal fun IngredientsSection(
    ingredients: List<IngredientUi>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.recipe_ingredients))
        if (ingredients.isEmpty()) {
            MutedText(stringResource(R.string.recipe_no_ingredients))
        } else {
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
}

@Composable
internal fun MethodSection(steps: List<StepUi>, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.recipe_method))
        if (steps.isEmpty()) {
            MutedText(stringResource(R.string.recipe_no_steps))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                steps.forEach { step ->
                    StepCard(
                        number = step.number,
                        text = step.text,
                        ingredients = step.ingredients,
                        timerSeconds = step.timerSeconds,
                    )
                }
            }
        }
    }
}

@Composable
internal fun NotesPreview(note: NoteUi?, onOpenNotes: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(
            title = stringResource(R.string.recipe_notes),
            action = {
                TextButton(onClick = onOpenNotes) {
                    Text(stringResource(R.string.recipe_all_notes))
                }
            },
        )
        if (note == null) {
            MutedText(stringResource(R.string.recipe_no_notes))
        } else {
            Text(
                text = note.body,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = if (note.fromChat) {
                note.time + " · " + stringResource(R.string.recipe_from_chat)
            } else {
                note.time
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun DishPhotoSection(
    photoAvailable: Boolean,
    thumbnails: List<ThumbnailUi>,
    onPickPhoto: () -> Unit,
    onRemovePhoto: () -> Unit,
    onChooseThumbnail: (Int) -> Unit,
    onDiscardThumbnails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.recipe_dish_photo))
        if (thumbnails.isNotEmpty()) {
            MutedText(stringResource(R.string.recipe_frames_ready))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                thumbnails.forEach { candidate ->
                    CandidateFrame(candidate = candidate, onChoose = onChooseThumbnail)
                }
            }
            TextButton(onClick = onDiscardThumbnails) {
                Text(stringResource(R.string.recipe_discard_frames))
            }
        } else {
            if (!photoAvailable) {
                MutedText(stringResource(R.string.recipe_no_photo))
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = onPickPhoto) {
                    Text(stringResource(R.string.recipe_upload_photo))
                }
                if (photoAvailable) {
                    TextButton(onClick = onRemovePhoto) {
                        Text(stringResource(R.string.recipe_remove_photo))
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidateFrame(candidate: ThumbnailUi, onChoose: (Int) -> Unit) {
    Column(
        modifier = Modifier.width(96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            modifier = Modifier.size(88.dp).clickable { onChoose(candidate.index) },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
        ) {
            AsyncImage(
                model = candidate.photo,
                contentDescription = stringResource(
                    R.string.recipe_frame_description,
                    candidate.seconds,
                ),
                contentScale = ContentScale.Crop,
                modifier = Modifier.padding(3.dp).clip(CircleShape).fillMaxSize(),
            )
        }
        Text(
            text = stringResource(R.string.recipe_frame_seconds, candidate.seconds),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun FilingSection(
    folder: String,
    cuisine: String,
    onSave: (folder: String, cuisine: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var folderChoice by remember(folder) { mutableStateOf(folder) }
    var cuisineChoice by remember(cuisine) { mutableStateOf(cuisine) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.recipe_filed_in))
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                FilingPicker(
                    label = stringResource(R.string.recipe_folder),
                    options = Shelf.Folders.folders,
                    selected = folderChoice,
                    onSelect = { folderChoice = it },
                )
                FilingPicker(
                    label = stringResource(R.string.recipe_cuisine),
                    options = Shelf.Cuisines.folders,
                    selected = cuisineChoice,
                    onSelect = { cuisineChoice = it },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = { onSave(folderChoice, cuisineChoice) }) {
                        Text(stringResource(R.string.recipe_save))
                    }
                }
            }
        }
    }
}

@Composable
private fun FilingPicker(
    label: String,
    options: List<Folder>,
    selected: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val none = stringResource(R.string.recipe_none)
    val shown = options.firstOrNull { it.slug == selected }?.name ?: none
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.labelLarge)
        Box {
            TextButton(onClick = { expanded = true }) {
                Text(shown)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(none) },
                    onClick = {
                        onSelect("")
                        expanded = false
                    },
                )
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.name) },
                        onClick = {
                            onSelect(option.slug)
                            expanded = false
                        },
                        trailingIcon = if (option.slug == selected) {
                            { Icon(Icons.Filled.Check, contentDescription = null) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MutedText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
