package com.reciperepository.app.ui.library

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.search.CUISINES
import com.reciperepository.app.search.FolderRef
import com.reciperepository.app.search.LibraryResult
import com.reciperepository.app.search.Shelf
import com.reciperepository.app.search.Stack
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ExpressiveFab
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.theme.RecipeTheme
import com.reciperepository.app.work.ActiveItem
import com.reciperepository.app.work.WorkDestination
import java.io.File

/** The library's user actions, passed down from the navigation host. */
class LibraryActions(
    val addRecipe: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openRecipe: (String) -> Unit = {},
    val setQuery: (String) -> Unit = {},
    val clearQuery: () -> Unit = {},
    val setShelf: (Shelf) -> Unit = {},
    val openFolder: (FolderRef) -> Unit = {},
    val closeFolder: () -> Unit = {},
    val retry: () -> Unit = {},
    val openWork: (ActiveItem) -> Unit = {},
    val dismissWork: (ActiveItem) -> Unit = {},
)

/** The compact library route: cards push the Recipe route; back closes an open folder. */
@Composable
fun LibraryRoute(
    onAddRecipe: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRecipe: (String) -> Unit,
    onOpenWork: (WorkDestination) -> Unit,
) {
    val viewModel = appViewModel { container, _ ->
        LibraryViewModel(container.librarySearch, container.images, container.activeWork)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.inFolder) { viewModel.closeFolder() }
    LibraryScreen(
        state = state,
        actions = viewModel.actions(onAddRecipe, onOpenSettings, onOpenRecipe, onOpenWork),
        photoFor = viewModel::photo,
    )
}

/** The library's actions: the ViewModel's own, plus the navigation the host supplies. */
internal fun LibraryViewModel.actions(
    addRecipe: () -> Unit,
    openSettings: () -> Unit,
    openRecipe: (String) -> Unit,
    openWork: (WorkDestination) -> Unit,
): LibraryActions = LibraryActions(
    addRecipe = addRecipe,
    openSettings = openSettings,
    openRecipe = openRecipe,
    setQuery = ::setQuery,
    clearQuery = ::clearQuery,
    setShelf = ::setShelf,
    openFolder = ::openFolder,
    closeFolder = ::closeFolder,
    retry = ::retry,
    openWork = { item ->
        settle(item)
        openWork(item.destination)
    },
    dismissWork = ::settle,
)

/** The library page: live search, the saved shelf, and the pages it selects. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    state: LibraryUiState,
    actions: LibraryActions,
    modifier: Modifier = Modifier,
    photoFor: (LibraryCard) -> File? = { null },
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val result = (state.content as? LibraryContent.Ready)?.result
    val showShelf = result != null && result !is LibraryResult.EmptyLibrary
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(R.string.library_title),
                subtitle = librarySubtitle(state.content),
                scrollBehavior = scrollBehavior,
                actions = {
                    IconButton(onClick = actions.openSettings) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.library_settings),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            ExpressiveFab(
                text = stringResource(R.string.library_add_recipe),
                icon = Icons.Filled.Add,
                onClick = actions.addRecipe,
            )
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .speckleBackground(),
        ) {
            val wide = maxWidth >= 600.dp
            Column(
                modifier = Modifier
                    .widthIn(max = 1160.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .align(Alignment.TopCenter)
                    .padding(horizontal = if (wide) 24.dp else 16.dp),
            ) {
                LibrarySearchField(
                    query = state.query,
                    onQueryChange = actions.setQuery,
                    onClear = actions.clearQuery,
                    modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                )
                if (showShelf) {
                    ShelfPicker(
                        selected = state.shelf,
                        onSelect = actions.setShelf,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                if (state.active.isNotEmpty()) {
                    ActiveWorkStrip(
                        items = state.active,
                        onOpen = actions.openWork,
                        onDismiss = actions.dismissWork,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                LibraryBody(
                    content = state.content,
                    twoColumns = wide,
                    actions = actions,
                    photoFor = photoFor,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .nestedScroll(scrollBehavior.nestedScrollConnection),
                )
            }
        }
    }
}

@Composable
private fun LibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.library_search_label)
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = label },
        placeholder = { Text(stringResource(R.string.library_search_placeholder)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isEmpty()) {
            null
        } else {
            {
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.library_search_clear),
                    )
                }
            }
        },
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ShelfPicker(
    selected: Shelf,
    onSelect: (Shelf) -> Unit,
    modifier: Modifier = Modifier,
) {
    val az = stringResource(R.string.library_shelf_az)
    val folders = stringResource(R.string.library_shelf_folders)
    val cuisines = stringResource(R.string.library_shelf_cuisines)
    ButtonGroup(
        overflowIndicator = { menuState ->
            ButtonGroupDefaults.OverflowIndicator(menuState = menuState)
        },
        modifier = modifier.fillMaxWidth(),
    ) {
        toggleableItem(
            checked = selected == Shelf.Az,
            label = az,
            onCheckedChange = { onSelect(Shelf.Az) },
            weight = 1f,
        )
        toggleableItem(
            checked = selected == Shelf.Folders,
            label = folders,
            onCheckedChange = { onSelect(Shelf.Folders) },
            weight = 1f,
        )
        toggleableItem(
            checked = selected == Shelf.Cuisines,
            label = cuisines,
            onCheckedChange = { onSelect(Shelf.Cuisines) },
            weight = 1f,
        )
    }
}

@Composable
private fun librarySubtitle(content: LibraryContent): String? {
    val result = (content as? LibraryContent.Ready)?.result ?: return null
    return when (result) {
        is LibraryResult.Listing ->
            if (result.folder == null) {
                pluralStringResource(R.plurals.library_count_az, result.total, result.total)
            } else {
                null
            }

        is LibraryResult.Stacks -> when (result.shelf) {
            Shelf.Folders ->
                pluralStringResource(R.plurals.library_count_folders, result.total, result.total)

            Shelf.Cuisines ->
                pluralStringResource(R.plurals.library_count_cuisines, result.total, result.total)

            Shelf.Az -> null
        }

        else -> null
    }
}

/** The library view's names, as the server writes them. */
internal val Shelf.labelRes: Int
    get() = when (this) {
        Shelf.Az -> R.string.library_shelf_az
        Shelf.Folders -> R.string.library_shelf_folders
        Shelf.Cuisines -> R.string.library_shelf_cuisines
    }

private fun previewCard(title: String, added: String, cuisine: String = ""): LibraryCard =
    LibraryCard(
        id = title,
        title = title,
        description = "",
        servings = 4,
        prepMinutes = 10,
        cookMinutes = 25,
        thumbnailPath = null,
        folder = "",
        cuisine = cuisine,
        createdAt = "2026-10-15T09:05:00+02:00",
        updatedAt = "2026-10-15T09:05:00+02:00",
        ingredients = emptyList(),
        added = added,
    )

private val previewRecipes = listOf(
    previewCard("Banana bread", "15 Oct 2026"),
    previewCard("Thai green curry", "2 Nov 2026", cuisine = "Thai"),
)

private val previewListing = LibraryUiState(
    content = LibraryContent.Ready(
        LibraryResult.Listing(
            shelf = Shelf.Az,
            folder = null,
            recipes = previewRecipes,
            total = previewRecipes.size,
        ),
    ),
)

@Preview(name = "Library light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun LibraryContentPreview() {
    RecipeTheme(dynamicColor = false) {
        LibraryScreen(state = previewListing, actions = LibraryActions())
    }
}

@Preview(name = "Library stacks light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library stacks dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun LibraryStacksPreview() {
    val thai = CUISINES.first { it.slug == "thai" }
    val state = LibraryUiState(
        shelf = Shelf.Cuisines,
        content = LibraryContent.Ready(
            LibraryResult.Stacks(
                shelf = Shelf.Cuisines,
                stacks = listOf(Stack(thai, 2, listOf("Pad kra pao", "Thai green curry"), 1)),
                total = 2,
            ),
        ),
    )
    RecipeTheme(dynamicColor = false) {
        LibraryScreen(state = state, actions = LibraryActions())
    }
}

@Preview(name = "Library search light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library search dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun LibrarySearchPreview() {
    val thai = CUISINES.first { it.slug == "thai" }
    val state = LibraryUiState(
        query = "thai food",
        content = LibraryContent.Ready(
            LibraryResult.Search(
                query = "thai food",
                folder = FolderRef(Shelf.Cuisines, thai),
                recipes = previewRecipes,
            ),
        ),
    )
    RecipeTheme(dynamicColor = false) {
        LibraryScreen(state = state, actions = LibraryActions())
    }
}

@Preview(name = "Library empty light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library empty dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun LibraryEmptyPreview() {
    RecipeTheme(dynamicColor = false) {
        LibraryScreen(
            state = LibraryUiState(content = LibraryContent.Ready(LibraryResult.EmptyLibrary)),
            actions = LibraryActions(),
        )
    }
}

@Preview(name = "Library error light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun LibraryErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        LibraryScreen(
            state = LibraryUiState(content = LibraryContent.Failed(GENERIC_FAILURE)),
            actions = LibraryActions(),
        )
    }
}

@Preview(name = "Library loading light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Library loading dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun LibraryLoadingPreview() {
    RecipeTheme(dynamicColor = false) {
        LibraryScreen(state = LibraryUiState(), actions = LibraryActions())
    }
}
