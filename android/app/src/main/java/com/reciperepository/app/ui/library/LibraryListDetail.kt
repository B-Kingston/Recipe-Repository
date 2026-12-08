package com.reciperepository.app.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation.ThreePaneScaffoldPredictiveBackHandler
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.EmptyState
import com.reciperepository.app.ui.nav.RecipeWithChat
import com.reciperepository.app.ui.recipe.RecipeScreen
import com.reciperepository.app.work.WorkDestination
import kotlinx.coroutines.launch

/**
 * The expanded library: the list and the selected recipe side by side. Selecting
 * a ticket swaps the detail pane instead of pushing a route; back clears it.
 * The selected recipe's id is the navigator's content key, so rotation keeps it.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun LibraryListDetailRoute(
    onAddRecipe: () -> Unit,
    onOpenSettings: () -> Unit,
    onEditRecipe: (String) -> Unit,
    onOpenVersions: (String) -> Unit,
    onOpenNotes: (String) -> Unit,
    onOpenWork: (WorkDestination) -> Unit,
) {
    val viewModel = appViewModel { container, _ ->
        LibraryViewModel(container.librarySearch, container.images, container.activeWork)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val navigator = rememberListDetailPaneScaffoldNavigator<String>()
    val scope = rememberCoroutineScope()
    val selected = navigator.currentDestination?.contentKey

    ThreePaneScaffoldPredictiveBackHandler(
        navigator = navigator,
        backBehavior = BackNavigationBehavior.PopUntilScaffoldValueChange,
    )
    BackHandler(enabled = selected == null && state.inFolder) { viewModel.closeFolder() }

    val actions = remember(viewModel, navigator, onAddRecipe, onOpenWork) {
        viewModel.actions(
            addRecipe = onAddRecipe,
            openRecipe = { card ->
                scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, card.id) }
            },
            openWork = onOpenWork,
        )
    }

    ListDetailPaneScaffold(
        directive = navigator.scaffoldDirective,
        scaffoldState = navigator.scaffoldState,
        listPane = {
            LibraryScreen(
                state = state,
                actions = actions,
                photoFor = viewModel::photo,
            )
        },
        detailPane = {
            if (selected == null) {
                PickRecipe()
            } else {
                val closeDetail: () -> Unit = { scope.launch { navigator.navigateBack() } }
                RecipeWithChat(selected, onOpenSettings = onOpenSettings) { ask ->
                    RecipeScreen(
                        recipeId = selected,
                        onBack = closeDetail,
                        onEdit = { onEditRecipe(selected) },
                        onVersions = { onOpenVersions(selected) },
                        onNotes = { onOpenNotes(selected) },
                        onAsk = ask,
                        onDeleted = closeDetail,
                    )
                }
            }
        },
    )
}

@Composable
private fun PickRecipe(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        EmptyState(
            title = stringResource(R.string.library_pick_recipe_title),
            message = stringResource(R.string.library_pick_recipe_message),
        )
    }
}
