package com.reciperepository.app.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.reciperepository.app.ui.add.AddRecipeScreen
import com.reciperepository.app.ui.chat.ChatScreen
import com.reciperepository.app.ui.draft.DraftScreen
import com.reciperepository.app.ui.edit.EditRecipeScreen
import com.reciperepository.app.ui.importrun.ImportRunScreen
import com.reciperepository.app.ui.library.LibraryScreen
import com.reciperepository.app.ui.notes.NotesScreen
import com.reciperepository.app.ui.recipe.RecipeScreen
import com.reciperepository.app.ui.settings.SettingsScreen
import com.reciperepository.app.ui.versions.VersionsScreen

@Composable
fun AppNavHost(
    sharedText: String? = null,
    onSharedTextHandled: () -> Unit = {},
) {
    val navController = rememberNavController()

    LaunchedEffect(sharedText) {
        val text = sharedText ?: return@LaunchedEffect
        navController.navigate(AddRecipe(sharedText = text)) {
            launchSingleTop = true
        }
        onSharedTextHandled()
    }

    NavHost(navController = navController, startDestination = Library) {
        composable<Library> {
            LibraryScreen(
                onAddRecipe = { navController.navigate(AddRecipe()) },
                onOpenSettings = { navController.navigate(Settings) },
            )
        }
        composable<Recipe> { entry ->
            val route = entry.toRoute<Recipe>()
            RecipeScreen(recipeId = route.id, onBack = { navController.popBackStack() })
        }
        composable<EditRecipe> { entry ->
            val route = entry.toRoute<EditRecipe>()
            EditRecipeScreen(recipeId = route.id, onBack = { navController.popBackStack() })
        }
        composable<Versions> { entry ->
            val route = entry.toRoute<Versions>()
            VersionsScreen(recipeId = route.recipeId, onBack = { navController.popBackStack() })
        }
        composable<Notes> { entry ->
            val route = entry.toRoute<Notes>()
            NotesScreen(recipeId = route.recipeId, onBack = { navController.popBackStack() })
        }
        composable<Chat> { entry ->
            val route = entry.toRoute<Chat>()
            ChatScreen(recipeId = route.recipeId, onBack = { navController.popBackStack() })
        }
        composable<AddRecipe> { entry ->
            val route = entry.toRoute<AddRecipe>()
            AddRecipeScreen(
                sharedText = route.sharedText,
                onBack = { navController.popBackStack() },
            )
        }
        composable<Draft> { entry ->
            val route = entry.toRoute<Draft>()
            DraftScreen(draftId = route.id, onBack = { navController.popBackStack() })
        }
        composable<ImportRun> { entry ->
            val route = entry.toRoute<ImportRun>()
            ImportRunScreen(runId = route.id, onBack = { navController.popBackStack() })
        }
        composable<Settings> {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
    }
}
