package com.reciperepository.app.ui.edit

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.data.repo.Block
import com.reciperepository.app.data.repo.BlockMove
import com.reciperepository.app.data.repo.Step
import com.reciperepository.app.domain.Section
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.IngredientRow
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.StepCard
import com.reciperepository.app.ui.theme.RecipeTheme

/** The actions the stateless screen offers; the route wires them to the ViewModel. */
class EditActions(
    val onBack: () -> Unit,
    val onRetry: () -> Unit,
    val onDetailsChange: (DetailsDraft) -> Unit,
    val onSaveDetails: () -> Unit,
    val onAddBlock: (Section) -> Unit,
    val onEditBlock: (id: String, section: Section) -> Unit,
    val onEditorChange: (BlockDraft) -> Unit,
    val onSaveBlock: () -> Unit,
    val onCancelBlock: () -> Unit,
    val onMoveBlock: (id: String, move: BlockMove) -> Unit,
    val onDeleteBlock: (id: String, section: Section) -> Unit,
    val onConfirmDelete: () -> Unit,
    val onDismissDelete: () -> Unit,
    val onConfirmDiscard: () -> Unit,
    val onDismissDiscard: () -> Unit,
    val onNoticeShown: () -> Unit,
)

/** Nav entry for editing one recipe. */
@Composable
fun EditRecipeScreen(recipeId: String, onBack: () -> Unit) {
    val viewModel = appViewModel { container, _ ->
        EditRecipeViewModel(recipeId, container.recipes)
    }
    EditScreenHost(viewModel, onBack)
}

/**
 * Collects the ViewModel and guards leaving: a changed details form or an open block
 * form asks before the edit is thrown away.
 */
@Composable
internal fun EditScreenHost(viewModel: EditRecipeViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val content = state as? EditUiState.Content
    val leave = {
        if (content?.hasUnsavedChanges == true) viewModel.requestDiscard() else onBack()
    }
    BackHandler(onBack = leave)
    LaunchedEffect(content?.savedDetails) {
        if (content?.savedDetails == true) onBack()
    }
    EditScreen(
        state = state,
        actions = EditActions(
            onBack = leave,
            onRetry = viewModel::retry,
            onDetailsChange = viewModel::updateDetails,
            onSaveDetails = viewModel::saveDetails,
            onAddBlock = viewModel::addBlock,
            onEditBlock = viewModel::editBlock,
            onEditorChange = viewModel::updateDraft,
            onSaveBlock = viewModel::saveBlock,
            onCancelBlock = viewModel::cancelBlock,
            onMoveBlock = viewModel::moveBlock,
            onDeleteBlock = viewModel::requestDelete,
            onConfirmDelete = viewModel::confirmDelete,
            onDismissDelete = viewModel::dismissDelete,
            onConfirmDiscard = {
                viewModel.dismissDiscard()
                onBack()
            },
            onDismissDiscard = viewModel::dismissDiscard,
            onNoticeShown = viewModel::noticeShown,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditScreen(
    state: EditUiState,
    actions: EditActions,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val notice = (state as? EditUiState.Content)?.notice
    val noticeText = notice?.let { editNoticeText(it) }
    LaunchedEffect(noticeText) {
        if (noticeText != null) {
            snackbars.showSnackbar(noticeText)
            actions.onNoticeShown()
        }
    }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.edit_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.edit_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = screenPadding(), vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                when (state) {
                    EditUiState.Loading -> LoadingState()
                    is EditUiState.Failed -> ErrorState(state.message, onRetry = actions.onRetry)
                    is EditUiState.Content -> EditContent(state, actions)
                }
            }
        }
    }
    content(state)?.pendingDelete?.let { target ->
        val ingredient = target.section == Section.Ingredient
        ConfirmDialog(
            title = stringResource(
                if (ingredient) R.string.edit_delete_ingredient_title else R.string.edit_delete_step_title,
            ),
            message = stringResource(R.string.edit_delete_message),
            confirmLabel = stringResource(
                if (ingredient) R.string.edit_delete_ingredient else R.string.edit_delete_step,
            ),
            onConfirm = actions.onConfirmDelete,
            onDismissRequest = actions.onDismissDelete,
            destructive = true,
        )
    }
    if (content(state)?.confirmDiscard == true) {
        ConfirmDialog(
            title = stringResource(R.string.edit_discard_title),
            message = stringResource(R.string.edit_discard_message),
            confirmLabel = stringResource(R.string.edit_discard),
            onConfirm = actions.onConfirmDiscard,
            onDismissRequest = actions.onDismissDiscard,
            dismissLabel = stringResource(R.string.edit_keep_editing),
            destructive = true,
        )
    }
}

@Composable
private fun EditContent(state: EditUiState.Content, actions: EditActions) {
    DetailsForm(state.details, state.busy, actions)
    IngredientsSection(state, actions)
    MethodSection(state, actions)
}

@Composable
private fun DetailsForm(details: DetailsDraft, busy: Boolean, actions: EditActions) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(title = stringResource(R.string.edit_details))
            OutlinedTextField(
                value = details.title,
                onValueChange = { actions.onDetailsChange(details.copy(title = it.take(TITLE_MAX))) },
                modifier = Modifier.fillMaxWidth().testTag(TAG_TITLE),
                label = { Text(stringResource(R.string.edit_title_label)) },
                singleLine = true,
            )
            OutlinedTextField(
                value = details.plateName,
                onValueChange = {
                    actions.onDetailsChange(details.copy(plateName = it.take(PLATE_NAME_MAX)))
                },
                modifier = Modifier.fillMaxWidth().testTag(TAG_PLATE_NAME),
                label = { Text(stringResource(R.string.edit_plate_name_label)) },
                placeholder = { Text(stringResource(R.string.edit_plate_name_placeholder)) },
                singleLine = true,
            )
            OutlinedTextField(
                value = details.description,
                onValueChange = {
                    actions.onDetailsChange(details.copy(description = it.take(DESCRIPTION_MAX)))
                },
                modifier = Modifier.fillMaxWidth().testTag(TAG_DESCRIPTION),
                label = { Text(stringResource(R.string.edit_description_label)) },
                minLines = 3,
                maxLines = 6,
            )
            NumberField(
                value = details.servings,
                label = stringResource(R.string.edit_servings_label),
                onChange = { actions.onDetailsChange(details.copy(servings = it)) },
                modifier = Modifier.fillMaxWidth().testTag(TAG_SERVINGS),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField(
                    value = details.prepMinutes,
                    label = stringResource(R.string.edit_prep_label),
                    onChange = { actions.onDetailsChange(details.copy(prepMinutes = it)) },
                    modifier = Modifier.weight(1f).testTag(TAG_PREP),
                )
                NumberField(
                    value = details.cookMinutes,
                    label = stringResource(R.string.edit_cook_label),
                    onChange = { actions.onDetailsChange(details.copy(cookMinutes = it)) },
                    modifier = Modifier.weight(1f).testTag(TAG_COOK),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = actions.onSaveDetails, enabled = !busy) {
                    Text(stringResource(R.string.edit_save_details))
                }
                TextButton(onClick = actions.onBack) {
                    Text(stringResource(R.string.edit_cancel))
                }
            }
        }
    }
}

@Composable
private fun NumberField(
    value: String,
    label: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { input ->
            if (input.all { it in '0'..'9' }) onChange(input)
        },
        modifier = modifier,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun IngredientsSection(state: EditUiState.Content, actions: EditActions) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(title = stringResource(R.string.edit_ingredients))
        if (state.ingredients.isEmpty()) {
            Text(
                text = stringResource(R.string.edit_no_ingredients),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.ingredients.forEachIndexed { index, block ->
            val editor = state.editor?.takeIf { it.saved.id == block.id }
            if (editor != null) {
                BlockForm(editor, state.busy, actions)
            } else {
                val editing = state.editor == null
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IngredientRow(
                        text = block.text,
                        quantity = block.quantity,
                        modifier = Modifier.weight(1f),
                        unit = block.unit,
                        optional = block.optional,
                        onClick = if (editing) {
                            { actions.onEditBlock(block.id, Section.Ingredient) }
                        } else {
                            null
                        },
                    )
                    if (editing) {
                        BlockMenu(
                            name = block.text,
                            section = Section.Ingredient,
                            canMoveUp = index > 0,
                            canMoveDown = index < state.ingredients.lastIndex,
                            onMove = { actions.onMoveBlock(block.id, it) },
                            onDelete = { actions.onDeleteBlock(block.id, Section.Ingredient) },
                        )
                    }
                }
            }
        }
        val adding = state.editor?.takeIf {
            it.isNew && it.draft.section == Section.Ingredient
        }
        when {
            adding != null -> BlockForm(adding, state.busy, actions)
            state.editor == null -> AddBlockButton(
                label = stringResource(R.string.edit_add_ingredient),
                onClick = { actions.onAddBlock(Section.Ingredient) },
            )
        }
    }
}

@Composable
private fun MethodSection(state: EditUiState.Content, actions: EditActions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.edit_method))
        if (state.steps.isEmpty()) {
            Text(
                text = stringResource(R.string.edit_no_steps),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.steps.forEachIndexed { index, step ->
            val editor = state.editor?.takeIf { it.saved.id == step.id }
            if (editor != null) {
                BlockForm(editor, state.busy, actions)
            } else {
                val editing = state.editor == null
                Row(verticalAlignment = Alignment.Top) {
                    StepCard(
                        number = index + 1,
                        text = step.text,
                        modifier = Modifier.weight(1f),
                        ingredients = step.ingredients,
                        onClick = if (editing) {
                            { actions.onEditBlock(step.id, Section.Step) }
                        } else {
                            null
                        },
                    )
                    if (editing) {
                        BlockMenu(
                            name = stringResource(R.string.edit_step_number, index + 1),
                            section = Section.Step,
                            canMoveUp = index > 0,
                            canMoveDown = index < state.steps.lastIndex,
                            onMove = { actions.onMoveBlock(step.id, it) },
                            onDelete = { actions.onDeleteBlock(step.id, Section.Step) },
                        )
                    }
                }
            }
        }
        val adding = state.editor?.takeIf { it.isNew && it.draft.section == Section.Step }
        when {
            adding != null -> BlockForm(adding, state.busy, actions)
            state.editor == null -> AddBlockButton(
                label = stringResource(R.string.edit_add_step),
                onClick = { actions.onAddBlock(Section.Step) },
            )
        }
    }
}

@Composable
private fun editNoticeText(notice: EditNotice): String = when (notice) {
    EditNotice.TitleRequired -> stringResource(R.string.edit_title_required)
    EditNotice.PlateNameInvalid -> stringResource(R.string.edit_plate_name_invalid)
    EditNotice.NumbersInvalid -> stringResource(R.string.edit_numbers_invalid)
    EditNotice.BlockTextRequired -> stringResource(R.string.edit_block_text_required)
    is EditNotice.Error -> notice.text
}

private fun content(state: EditUiState): EditUiState.Content? = state as? EditUiState.Content

@Composable
private fun screenPadding(): Dp =
    if (LocalConfiguration.current.screenWidthDp >= 600) 24.dp else 16.dp

/** The title and description caps the server's edit form puts on its fields. */
private const val TITLE_MAX = 180
private const val DESCRIPTION_MAX = 1000
private const val PLATE_NAME_MAX = 16

internal const val TAG_TITLE = "edit-title"
internal const val TAG_PLATE_NAME = "edit-plate-name"
internal const val TAG_DESCRIPTION = "edit-description"
internal const val TAG_SERVINGS = "edit-servings"
internal const val TAG_PREP = "edit-prep"
internal const val TAG_COOK = "edit-cook"

private fun previewActions() = EditActions(
    onBack = {},
    onRetry = {},
    onDetailsChange = {},
    onSaveDetails = {},
    onAddBlock = {},
    onEditBlock = { _, _ -> },
    onEditorChange = {},
    onSaveBlock = {},
    onCancelBlock = {},
    onMoveBlock = { _, _ -> },
    onDeleteBlock = { _, _ -> },
    onConfirmDelete = {},
    onDismissDelete = {},
    onConfirmDiscard = {},
    onDismissDiscard = {},
    onNoticeShown = {},
)

private fun previewDetails() = DetailsDraft(
    title = "Shakshuka",
    plateName = "Shakshuka",
    description = "Eggs poached in a spiced tomato sauce.",
    servings = "4",
    prepMinutes = "10",
    cookMinutes = "25",
)

@Preview(name = "Edit content light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Edit content dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun EditContentPreview() {
    RecipeTheme(dynamicColor = false) {
        EditScreen(
            state = EditUiState.Content(
                details = previewDetails(),
                baseline = previewDetails(),
                ingredients = listOf(
                    Block(
                        id = "ingredient",
                        section = Section.Ingredient,
                        position = 0,
                        text = "plain flour",
                        quantity = "200",
                        unit = "g",
                        optional = false,
                    ),
                ),
                steps = listOf(
                    Step(
                        id = "step",
                        position = 0,
                        text = "Whisk the eggs until pale.",
                        ingredients = listOf("3 eggs"),
                    ),
                ),
            ),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Edit empty light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Edit empty dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun EditEmptyPreview() {
    RecipeTheme(dynamicColor = false) {
        EditScreen(
            state = EditUiState.Content(
                details = previewDetails().copy(title = ""),
                baseline = previewDetails(),
                ingredients = emptyList(),
                steps = emptyList(),
            ),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Edit error light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Edit error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun EditErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        EditScreen(
            state = EditUiState.Failed("That page was not found."),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Edit loading light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Edit loading dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun EditLoadingPreview() {
    RecipeTheme(dynamicColor = false) {
        EditScreen(state = EditUiState.Loading, actions = previewActions())
    }
}
