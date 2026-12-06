package com.reciperepository.app.ui.versions

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.IngredientRow
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.StepCard
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.theme.RecipeTheme

/** What the versions screen's buttons do; the route wires them to the ViewModel. */
internal class VersionsActions(
    val onBack: () -> Unit = {},
    val onSelectVersion: (Long?) -> Unit = {},
    val onRestore: (Long) -> Unit = {},
    val onDeleteVersion: (Long) -> Unit = {},
    val onRetry: () -> Unit = {},
)

/** The recipe's saved versions, restored or deleted; the nav host opens it from the recipe. */
@Composable
fun VersionsScreen(recipeId: String, onBack: () -> Unit) {
    val viewModel = appViewModel<VersionsViewModel>(key = "versions-$recipeId") { container, _ ->
        VersionsViewModel(
            recipes = container.recipes,
            notes = container.notes,
            recipeId = recipeId,
        )
    }
    VersionsRoute(viewModel = viewModel, onBack = onBack)
}

@Composable
internal fun VersionsRoute(viewModel: VersionsViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val actions = VersionsActions(
        onBack = onBack,
        onSelectVersion = viewModel::selectVersion,
        onRestore = viewModel::restore,
        onDeleteVersion = viewModel::deleteVersion,
        onRetry = viewModel::retry,
    )
    val message = (state as? VersionsUiState.Content)?.message
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            viewModel.dismissMessage()
        }
    }
    val restored = (state as? VersionsUiState.Content)?.restored == true
    LaunchedEffect(restored) {
        if (restored) onBack()
    }
    VersionsContent(state = state, actions = actions, snackbarHostState = snackbar)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VersionsContent(
    state: VersionsUiState,
    actions: VersionsActions,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    var confirmRestore by remember { mutableStateOf<Long?>(null) }
    var confirmDelete by remember { mutableStateOf<Long?>(null) }
    val scrollBehavior =
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(R.string.versions_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.versions_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
                .speckleBackground(),
        ) {
            when (state) {
                VersionsUiState.Loading -> LoadingState(
                    modifier = Modifier.align(Alignment.Center),
                    label = stringResource(R.string.versions_loading),
                )

                is VersionsUiState.Failed -> ErrorState(
                    message = state.message,
                    onRetry = actions.onRetry,
                    modifier = Modifier.align(Alignment.Center),
                )

                is VersionsUiState.Content -> VersionsSheet(
                    content = state,
                    actions = actions,
                    onRestore = { confirmRestore = it },
                    onDelete = { confirmDelete = it },
                )
            }
        }
    }
    confirmRestore?.let { version ->
        ConfirmDialog(
            title = stringResource(R.string.versions_restore_title),
            message = stringResource(R.string.versions_restore_message, version),
            confirmLabel = stringResource(R.string.versions_restore),
            onConfirm = {
                confirmRestore = null
                actions.onRestore(version)
            },
            onDismissRequest = { confirmRestore = null },
        )
    }
    confirmDelete?.let { version ->
        ConfirmDialog(
            title = stringResource(R.string.versions_delete_title, version),
            message = stringResource(R.string.versions_delete_message),
            confirmLabel = stringResource(R.string.versions_delete),
            destructive = true,
            onConfirm = {
                confirmDelete = null
                actions.onDeleteVersion(version)
            },
            onDismissRequest = { confirmDelete = null },
        )
    }
}

@Composable
private fun VersionsSheet(
    content: VersionsUiState.Content,
    actions: VersionsActions,
    onRestore: (Long) -> Unit,
    onDelete: (Long) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        VersionTabs(content = content, onSelect = actions.onSelectVersion)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                content.detailError != null -> ErrorState(
                    message = content.detailError,
                    onRetry = { actions.onSelectVersion(null) },
                    modifier = Modifier.align(Alignment.Center),
                )

                content.shown == null -> LoadingState(
                    modifier = Modifier.align(Alignment.Center),
                    label = stringResource(R.string.versions_loading_version),
                )

                else -> SnapshotSheet(
                    content = content,
                    snapshot = content.shown,
                    onRestore = onRestore,
                    onDelete = onDelete,
                )
            }
        }
    }
}

@Composable
private fun VersionTabs(content: VersionsUiState.Content, onSelect: (Long?) -> Unit) {
    val selectedIndex = content.selected?.let { selected ->
        content.tabs.indexOfFirst { it.version == selected }.let { if (it < 0) 0 else it + 1 }
    } ?: 0
    SecondaryScrollableTabRow(selectedTabIndex = selectedIndex, edgePadding = 16.dp) {
        Tab(
            selected = selectedIndex == 0,
            onClick = { onSelect(null) },
            text = { Text(stringResource(R.string.versions_current)) },
        )
        content.tabs.forEachIndexed { index, tab ->
            val selected = selectedIndex == index + 1
            Tab(
                selected = selected,
                onClick = { onSelect(tab.version) },
                modifier = Modifier.heightIn(min = 64.dp),
                text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.versions_tab, tab.version, tab.label),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = tab.recorded,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun SnapshotSheet(
    content: VersionsUiState.Content,
    snapshot: VersionSnapshotUi,
    onRestore: (Long) -> Unit,
    onDelete: (Long) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val expanded = maxWidth >= 840.dp
        val edge = if (maxWidth >= 600.dp) 24.dp else 16.dp
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = if (expanded) 1160.dp else 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = edge, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Headline(snapshot = snapshot)
                VersionFacts(snapshot = snapshot)
                if (snapshot.version != null) {
                    val older = snapshot.version != content.newestVersion
                    if (older) {
                        TextButton(
                            onClick = { onDelete(snapshot.version) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.versions_delete),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    RestoreNotice(snapshot = snapshot, onRestore = onRestore)
                }
                if (expanded) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        VersionIngredients(
                            ingredients = snapshot.ingredients,
                            modifier = Modifier.width(360.dp),
                        )
                        VersionMethod(steps = snapshot.steps, modifier = Modifier.weight(1f))
                    }
                } else {
                    VersionIngredients(ingredients = snapshot.ingredients)
                    VersionMethod(steps = snapshot.steps)
                }
                if (content.notes.isNotEmpty()) {
                    VersionNotes(notes = content.notes)
                }
            }
        }
    }
}

@Composable
private fun Headline(snapshot: VersionSnapshotUi) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (snapshot.version != null) {
            Text(
                text = stringResource(
                    R.string.versions_eyebrow,
                    snapshot.version,
                    snapshot.label.orEmpty(),
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Text(text = snapshot.title, style = MaterialTheme.typography.displaySmall)
        if (snapshot.description.isNotEmpty()) {
            Text(
                text = snapshot.description,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VersionFacts(snapshot: VersionSnapshotUi) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (snapshot.recorded != null) {
            Fact(label = stringResource(R.string.versions_recorded), value = snapshot.recorded)
        }
        if (snapshot.servings != null) {
            Fact(
                label = stringResource(R.string.versions_serves),
                value = snapshot.servings.toString(),
            )
        }
        if (snapshot.prepMinutes != null) {
            Fact(
                label = stringResource(R.string.versions_prep),
                value = stringResource(R.string.versions_minutes, snapshot.prepMinutes),
            )
        }
        if (snapshot.cookMinutes != null) {
            Fact(
                label = stringResource(R.string.versions_cook),
                value = stringResource(R.string.versions_minutes, snapshot.cookMinutes),
            )
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = value, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun RestoreNotice(snapshot: VersionSnapshotUi, onRestore: (Long) -> Unit) {
    val version = snapshot.version ?: return
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (snapshot.recorded != null) {
                Text(
                    text = stringResource(R.string.versions_saved_copy, snapshot.recorded),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Button(onClick = { onRestore(version) }) {
                Text(stringResource(R.string.versions_restore))
            }
        }
    }
}

@Composable
private fun VersionIngredients(
    ingredients: List<VersionIngredientUi>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.versions_ingredients))
        if (ingredients.isEmpty()) {
            MutedText(stringResource(R.string.versions_no_ingredients))
        } else {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    ingredients.forEach { ingredient ->
                        IngredientRow(
                            text = ingredient.name,
                            quantity = ingredient.quantity,
                            unit = ingredient.unit,
                            optional = ingredient.optional,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionMethod(steps: List<VersionStepUi>, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.versions_method))
        if (steps.isEmpty()) {
            MutedText(stringResource(R.string.versions_no_steps))
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                steps.forEach { step ->
                    StepCard(
                        number = step.number,
                        text = step.text,
                        ingredients = step.ingredients,
                    )
                }
            }
        }
    }
}

@Composable
private fun VersionNotes(notes: List<VersionNoteUi>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionHeader(title = stringResource(R.string.versions_notes))
        notes.forEach { note ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (note.body.isNotEmpty()) {
                    Text(text = note.body, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    text = note.time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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

@Preview(name = "Versions light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Versions dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun VersionsPreview() {
    RecipeTheme(dynamicColor = false) {
        VersionsContent(state = previewVersions(), actions = VersionsActions())
    }
}

private fun previewVersions(): VersionsUiState.Content = VersionsUiState.Content(
    tabs = listOf(
        VersionTabUi(3, "Restored version 1", "16 Oct 2026, 08:12"),
        VersionTabUi(2, "Details edited", "15 Oct 2026, 22:11"),
        VersionTabUi(1, "Recipe created with AI", "15 Oct 2026, 18:04"),
    ),
    newestVersion = 3,
    selected = 3,
    shown = VersionSnapshotUi(
        version = 3,
        label = "Restored version 1",
        title = "Shakshuka",
        description = "Eggs poached in a spiced tomato sauce.",
        recorded = "16 Oct 2026, 08:12",
        servings = 4,
        prepMinutes = 10,
        cookMinutes = 25,
        ingredients = listOf(
            VersionIngredientUi("eggs", "6", "", false),
            VersionIngredientUi("tomatoes", "800", "g", false),
            VersionIngredientUi("olive oil", "2", "tbsp", true),
        ),
        steps = listOf(
            VersionStepUi(1, "Sizzle the olive oil in a wide pan.", listOf("2 tbsp olive oil")),
            VersionStepUi(2, "Simmer the tomatoes until thick.", listOf("800 g tomatoes")),
            VersionStepUi(3, "Crack in the eggs, cover, and poach.", listOf("6 eggs")),
        ),
    ),
    notes = listOf(VersionNoteUi("The eggs needed two extra minutes.", "16 Oct 2026, 08:30")),
)
