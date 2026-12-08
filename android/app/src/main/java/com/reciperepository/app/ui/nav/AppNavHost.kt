package com.reciperepository.app.ui.nav

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.window.core.layout.WindowSizeClass
import com.reciperepository.app.ui.add.AddRecipeScreen
import com.reciperepository.app.ui.draft.DraftScreen
import com.reciperepository.app.ui.edit.EditRecipeScreen
import com.reciperepository.app.ui.importrun.ImportRunScreen
import com.reciperepository.app.ui.library.LibraryListDetailRoute
import com.reciperepository.app.ui.rememberOpenUrl
import com.reciperepository.app.ui.library.LibraryRoute
import com.reciperepository.app.ui.notes.NotesScreen
import com.reciperepository.app.ui.recipe.RecipeScreen
import com.reciperepository.app.ui.settings.SettingsRoute
import com.reciperepository.app.ui.transfer.TransferScreen
import com.reciperepository.app.ui.versions.VersionsScreen
import com.reciperepository.app.work.WorkDestination

@OptIn(
    ExperimentalSharedTransitionApi::class,
    ExperimentalMaterial3ExpressiveApi::class,
    ExperimentalMaterial3AdaptiveApi::class,
)
@Composable
fun AppNavHost(
    sharedText: String? = null,
    onSharedTextHandled: () -> Unit = {},
    destination: WorkDestination? = null,
    onDestinationHandled: () -> Unit = {},
    onDraftOpened: (String) -> Unit = {},
) {
    val navController = rememberNavController()
    val openUrl = rememberOpenUrl()
    val listDetail = currentWindowAdaptiveInfoV2().windowSizeClass
        .isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND)
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

    LaunchedEffect(sharedText) {
        val text = sharedText ?: return@LaunchedEffect
        navController.navigate(AddRecipe(sharedText = text)) {
            launchSingleTop = true
        }
        onSharedTextHandled()
    }

    LaunchedEffect(destination) {
        val target = destination ?: return@LaunchedEffect
        navController.openWork(target)
        onDestinationHandled()
    }

    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this) {
            NavHost(
                navController = navController,
                startDestination = Library,
                enterTransition = {
                    slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, spatial) +
                        fadeIn(effects)
                },
                exitTransition = {
                    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Start, spatial) +
                        fadeOut(effects)
                },
                popEnterTransition = {
                    slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.End, spatial) +
                        fadeIn(effects)
                },
                popExitTransition = {
                    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, spatial) +
                        fadeOut(effects)
                },
            ) {
                composable<Library> {
                    val openWork: (WorkDestination) -> Unit = { target -> navController.openWork(target) }
                    if (listDetail) {
                        LibraryListDetailRoute(
                            onAddRecipe = { navController.navigate(AddRecipe()) },
                            onOpenSettings = { navController.navigate(Settings) },
                            onEditRecipe = { id -> navController.navigate(EditRecipe(id)) },
                            onOpenVersions = { id -> navController.navigate(Versions(id)) },
                            onOpenNotes = { id -> navController.navigate(Notes(id)) },
                            onOpenWork = openWork,
                        )
                    } else {
                        NavAnimatedDestination(this) {
                            LibraryRoute(
                                onAddRecipe = { navController.navigate(AddRecipe()) },
                                onOpenSettings = { navController.navigate(Settings) },
                                onOpenRecipe = { id -> navController.navigate(Recipe(id)) },
                                onOpenWork = openWork,
                            )
                        }
                    }
                }
                composable<Recipe> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<Recipe>()
                        RecipeWithChat(route.id, onOpenSettings = { navController.navigate(Settings) }) { ask ->
                            RecipeScreen(
                                recipeId = route.id,
                                onBack = { navController.popBackStack() },
                                onEdit = { navController.navigate(EditRecipe(route.id)) },
                                onVersions = { navController.navigate(Versions(route.id)) },
                                onNotes = { navController.navigate(Notes(route.id)) },
                                onAsk = ask,
                                onDeleted = { navController.popBackStack() },
                            )
                        }
                    }
                }
                composable<EditRecipe> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<EditRecipe>()
                        EditRecipeScreen(recipeId = route.id, onBack = { navController.popBackStack() })
                    }
                }
                composable<Versions> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<Versions>()
                        VersionsScreen(recipeId = route.recipeId, onBack = { navController.popBackStack() })
                    }
                }
                composable<Notes> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<Notes>()
                        NotesScreen(recipeId = route.recipeId, onBack = { navController.popBackStack() })
                    }
                }
                composable<AddRecipe> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<AddRecipe>()
                        AddRecipeScreen(
                            sharedText = route.sharedText,
                            onBack = { navController.popBackStack() },
                            onOpenDraft = { draftId ->
                                navController.navigate(Draft(draftId)) { popUpTo<AddRecipe> { inclusive = true } }
                            },
                            onOpenImport = { runId ->
                                navController.navigate(ImportRun(runId)) { popUpTo<AddRecipe> { inclusive = true } }
                            },
                            onOpenSettings = { navController.navigate(Settings) },
                            onRunInBackground = { navController.popBackStack<Library>(inclusive = false) },
                        )
                    }
                }
                composable<Draft> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<Draft>()
                        LaunchedEffect(route.id) { onDraftOpened(route.id) }
                        DraftScreen(
                            draftId = route.id,
                            onBack = { navController.popBackStack() },
                            onSaved = { recipeId ->
                                navController.navigate(Recipe(recipeId)) { popUpTo<Library>() }
                            },
                            onAltered = { draftId ->
                                navController.navigate(Draft(draftId)) { popUpTo<Draft> { inclusive = true } }
                            },
                            onAddRecipe = { navController.navigate(AddRecipe()) { popUpTo<Library>() } },
                            onOpenSettings = { navController.navigate(Settings) },
                        )
                    }
                }
                composable<ImportRun> { entry ->
                    NavAnimatedDestination(this) {
                        val route = entry.toRoute<ImportRun>()
                        ImportRunScreen(
                            runId = route.id,
                            onBack = { navController.popBackStack() },
                            onReviewDraft = { draftId ->
                                navController.navigate(Draft(draftId)) { popUpTo<ImportRun> { inclusive = true } }
                            },
                            onOpenSettings = { navController.navigate(Settings) },
                            onImportAnother = { navController.navigate(AddRecipe()) { popUpTo<Library>() } },
                            onRunInBackground = { navController.popBackStack<Library>(inclusive = false) },
                        )
                    }
                }
                composable<Settings> {
                    NavAnimatedDestination(this) {
                        SettingsRoute(
                            onBack = { navController.popBackStack() },
                            onOpenUrl = openUrl,
                            onOpenLibraryData = { navController.navigate(LibraryData) },
                        )
                    }
                }
                composable<LibraryData> {
                    NavAnimatedDestination(this) {
                        TransferScreen(onBack = { navController.popBackStack() })
                    }
                }
            }
        }
    }
}

/** Gives a destination the animated scope `Modifier.sharedPlate` flies inside. */
@Composable
private fun NavAnimatedDestination(
    scope: AnimatedVisibilityScope,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalNavAnimatedScope provides scope, content = content)
}

/**
 * A notification or strip item opens its screen on top of the library, so
 * Back always returns there. The Add route does not carry a job id yet, so
 * a generation opens the plain Add screen.
 */
private fun NavHostController.openWork(destination: WorkDestination) {
    when (destination) {
        is WorkDestination.ImportRun -> navigate(ImportRun(destination.runId)) { launchSingleTop = true }
        is WorkDestination.Draft -> navigate(Draft(destination.draftId)) { launchSingleTop = true }
        is WorkDestination.AddRecipe -> navigate(AddRecipe()) { launchSingleTop = true }
    }
}
