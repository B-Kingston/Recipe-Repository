package com.reciperepository.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.reciperepository.app.data.repo.DisplaySettings
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.ui.nav.AppNavHost
import com.reciperepository.app.ui.theme.RecipeTheme
import com.reciperepository.app.work.WorkDestination
import com.reciperepository.app.work.takeWorkDestination
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var sharedText by mutableStateOf<String?>(null)
    private var workDestination by mutableStateOf<WorkDestination?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        val container = (application as RecipeApp).container
        setContent {
            // Compose nothing until the saved display choice arrives: a cook who chose
            // Dark must never see a light first frame. The window background covers it.
            val display by container.settings.observeDisplaySettings()
                .collectAsStateWithLifecycle(initialValue = null as DisplaySettings?)
            val current = display ?: return@setContent
            val darkTheme = when (current.themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            RecipeTheme(darkTheme = darkTheme, dynamicColor = current.dynamicColour) {
                AppNavHost(
                    sharedText = sharedText,
                    onSharedTextHandled = { sharedText = null },
                    destination = workDestination,
                    onDestinationHandled = { workDestination = null },
                    onDraftOpened = { draftId ->
                        lifecycleScope.launch { container.activeWork.draftOpened(draftId) }
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        intent.takeWorkDestination()?.let { workDestination = it }
        if (intent.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!text.isNullOrBlank()) {
            sharedText = text
        }
    }
}
