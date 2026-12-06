package com.reciperepository.app.ui.nav

import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
import com.reciperepository.app.ui.chat.ChatPane
import com.reciperepository.app.ui.chat.ChatSheet

/**
 * A recipe and its chat: "Ask" opens the chat as a bottom sheet, or as a side pane
 * beside the recipe from 1200 dp (DESIGN.md "Chat"). [recipe] receives the Ask action.
 */
@Composable
fun RecipeWithChat(
    recipeId: String,
    onOpenSettings: () -> Unit,
    recipe: @Composable (onAsk: () -> Unit) -> Unit,
) {
    var chatOpen by rememberSaveable(recipeId) { mutableStateOf(false) }
    val context = LocalContext.current
    val openUrl = { url: String -> CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url)) }
    val sidePane = currentWindowAdaptiveInfoV2().windowSizeClass
        .isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_LARGE_LOWER_BOUND)
    val ask = { chatOpen = true }

    if (sidePane && chatOpen) {
        Row {
            Box(Modifier.weight(1f)) { recipe(ask) }
            ChatPane(
                recipeId = recipeId,
                onClose = { chatOpen = false },
                onOpenSettings = onOpenSettings,
                onOpenUrl = openUrl,
                modifier = Modifier.padding(8.dp),
            )
        }
    } else {
        recipe(ask)
        if (chatOpen) {
            ChatSheet(
                recipeId = recipeId,
                onDismiss = { chatOpen = false },
                onOpenSettings = onOpenSettings,
                onOpenUrl = openUrl,
            )
        }
    }
}
