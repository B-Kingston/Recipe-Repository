package com.reciperepository.app.ui.nav

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.reciperepository.app.R
import com.reciperepository.app.ui.components.GlassBackdrop
import com.reciperepository.app.ui.components.NavPill
import com.reciperepository.app.ui.components.NavPillDefaults
import com.reciperepository.app.ui.components.NavPillItem

/** The top-level destinations the floating pill switches between. */
internal enum class Tab(@param:StringRes val label: Int, val icon: ImageVector) {
    Library(R.string.nav_library, Icons.AutoMirrored.Filled.MenuBook),
    Add(R.string.nav_add, Icons.Filled.AddCircle),
    Settings(R.string.nav_settings, Icons.Filled.Settings),
}

/** The tab a destination belongs to, or null on a deeper screen (which hides the pill). */
private fun NavDestination.tab(): Tab? = when {
    hasRoute<Library>() -> Tab.Library
    hasRoute<AddRecipe>() -> Tab.Add
    hasRoute<Settings>() -> Tab.Settings
    else -> null
}

/**
 * Switches tabs: everything above the library is popped (and kept, so Add's
 * prompt survives a visit to Settings), then the tab's saved stack comes back.
 * Back from Add or Settings therefore always returns to the library.
 */
internal fun NavHostController.openTab(tab: Tab) {
    val route: Any = when (tab) {
        Tab.Library -> Library
        Tab.Add -> AddRecipe()
        Tab.Settings -> Settings
    }
    navigate(route) {
        popUpTo<Library> { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}

/**
 * The floating glass pill over [backdrop]: shown on Library, Add, and Settings,
 * it slides away on every deeper screen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TabPill(
    navController: NavHostController,
    backdrop: GlassBackdrop,
    modifier: Modifier = Modifier,
) {
    val entry by navController.currentBackStackEntryAsState()
    val current = entry?.destination?.tab()
    // While the pill slides away it keeps showing the tab it left.
    var last by remember { mutableStateOf(Tab.Library) }
    LaunchedEffect(current) { if (current != null) last = current }
    val selected = current ?: last
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val items = Tab.entries.map { NavPillItem(stringResource(it.label), it.icon) }
    AnimatedVisibility(
        visible = current != null,
        modifier = modifier
            .fillMaxSize()
            .wrapContentSize(Alignment.BottomCenter),
        enter = slideInVertically(spatial) { it } + fadeIn(effects),
        exit = slideOutVertically(spatial) { it } + fadeOut(effects),
    ) {
        NavPill(
            items = items,
            selectedIndex = selected.ordinal,
            onSelect = { index ->
                val tab = Tab.entries[index]
                if (tab != current) navController.openTab(tab)
            },
            backdrop = backdrop,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = NavPillDefaults.Margin),
        )
    }
}
