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
        if (BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_FAKE_CLOUD_LINK, false) == true) {
            lifecycleScope.launch { container.syncEngine.debugSeedCloudLinkForSmoke() }
        }
        setContent {
            // Compose nothing until the saved display choice is first read; after that a
            // recreated Activity gets it at once. Until then the window background, which
            // follows the system theme, shows.
            val display by container.displaySettings.collectAsStateWithLifecycle()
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

    override fun onStart() {
        super.onStart()
        (application as RecipeApp).container.syncCoordinator.onAppForeground()
    }

    override fun onStop() {
        (application as RecipeApp).container.syncCoordinator.onAppBackground()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private companion object {
        const val EXTRA_FAKE_CLOUD_LINK = "fake_cloud_link"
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
