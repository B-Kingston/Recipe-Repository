package com.reciperepository.app.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.reciperepository.app.AppContainer
import com.reciperepository.app.RecipeApp

/**
 * The one way screens build their ViewModel: from the app's [AppContainer] and the
 * navigation entry's [SavedStateHandle] (which holds the type-safe route's arguments;
 * read them with `handle.toRoute<Route>()`).
 */
@Composable
inline fun <reified VM : ViewModel> appViewModel(
    key: String? = null,
    crossinline create: (container: AppContainer, handle: SavedStateHandle) -> VM,
): VM = viewModel(
    key = key,
    factory = viewModelFactory {
        initializer {
            val app = checkNotNull(this[APPLICATION_KEY]) as RecipeApp
            create(app.container, createSavedStateHandle())
        }
    },
)
