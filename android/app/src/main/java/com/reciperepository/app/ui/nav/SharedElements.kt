package com.reciperepository.app.ui.nav

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/*
 * The library card's plate grows into the recipe hero's plate. The navigation host
 * provides both scopes; screens only apply Modifier.sharedPlate(recipeId), which does
 * nothing where no transition is running (previews, tests, the list-detail pane).
 */

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

val LocalNavAnimatedScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Shares the dish plate or photo of [recipeId] between the library card and the recipe hero. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedPlate(recipeId: String): Modifier {
    val transition = LocalSharedTransitionScope.current ?: return this
    val animated = LocalNavAnimatedScope.current ?: return this
    return with(transition) {
        this@sharedPlate.sharedElement(
            sharedContentState = rememberSharedContentState(key = "recipe-plate-$recipeId"),
            animatedVisibilityScope = animated,
        )
    }
}
