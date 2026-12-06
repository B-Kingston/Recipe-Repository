package com.reciperepository.app.ui.settings

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.ai.flow.ProviderHealth
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.theme.RecipeTheme

/** The settings' user actions, passed down from the navigation host. */
class SettingsActions(
    val onBack: () -> Unit = {},
    val onOpenUrl: (String) -> Unit = {},
    val retry: () -> Unit = {},
    val selectProvider: (String) -> Unit = {},
    val selectModel: (String) -> Unit = {},
    val selectEffort: (ReasoningEffort) -> Unit = {},
    val saveAi: () -> Unit = {},
    val checkLogin: (String) -> Unit = {},
    val startCodex: () -> Unit = {},
    val startClaude: () -> Unit = {},
    val dismissSignIn: () -> Unit = {},
    val updateClaudeCode: (String) -> Unit = {},
    val connectClaude: () -> Unit = {},
    val askRemoveEndpoint: (String) -> Unit = {},
    val askDisconnect: (String) -> Unit = {},
    val confirm: () -> Unit = {},
    val dismissConfirm: () -> Unit = {},
    val updateNewEndpointPreset: (String) -> Unit = {},
    val updateNewEndpointBaseUrl: (String) -> Unit = {},
    val updateNewEndpointModel: (String) -> Unit = {},
    val updateNewEndpointKey: (String) -> Unit = {},
    val addEndpoint: () -> Unit = {},
    val selectCleanerProvider: (String) -> Unit = {},
    val updateCleanerModel: (String) -> Unit = {},
    val loadCleanerModels: () -> Unit = {},
    val saveCleaner: () -> Unit = {},
    val selectWebSearchProvider: (String) -> Unit = {},
    val updateWebSearchKey: (String) -> Unit = {},
    val saveWebSearchKey: () -> Unit = {},
    val removeWebSearchKey: () -> Unit = {},
    val selectMeasurement: (MeasurementSystem) -> Unit = {},
    val saveUnits: () -> Unit = {},
    val setChatEnabled: (Boolean) -> Unit = {},
    val saveChat: () -> Unit = {},
    val selectTheme: (ThemeMode) -> Unit = {},
    val setDynamicColour: (Boolean) -> Unit = {},
    val saveDisplay: () -> Unit = {},
)

@Composable
fun SettingsRoute(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val viewModel = appViewModel { container, _ ->
        SettingsViewModel(container.aiSetup, container.settings)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    SettingsScreen(state = state, actions = viewModel.actions(onBack, onOpenUrl))
}

internal fun SettingsViewModel.actions(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
): SettingsActions = SettingsActions(
    onBack = onBack,
    onOpenUrl = onOpenUrl,
    retry = ::retry,
    selectProvider = ::selectProvider,
    selectModel = ::selectModel,
    selectEffort = ::selectEffort,
    saveAi = ::saveAi,
    checkLogin = ::checkLogin,
    startCodex = ::startCodexSignIn,
    startClaude = ::startClaudeSignIn,
    dismissSignIn = ::dismissSignIn,
    updateClaudeCode = ::updateClaudeCode,
    connectClaude = ::connectClaude,
    askRemoveEndpoint = ::askRemoveEndpoint,
    askDisconnect = ::askDisconnect,
    confirm = ::confirm,
    dismissConfirm = ::dismissConfirm,
    updateNewEndpointPreset = ::updateNewEndpointPreset,
    updateNewEndpointBaseUrl = ::updateNewEndpointBaseUrl,
    updateNewEndpointModel = ::updateNewEndpointModel,
    updateNewEndpointKey = ::updateNewEndpointKey,
    addEndpoint = ::addEndpoint,
    selectCleanerProvider = ::selectCleanerProvider,
    updateCleanerModel = ::updateCleanerModel,
    loadCleanerModels = ::loadCleanerModels,
    saveCleaner = ::saveCleaner,
    selectWebSearchProvider = ::selectWebSearchProvider,
    updateWebSearchKey = ::updateWebSearchKey,
    saveWebSearchKey = ::saveWebSearchKey,
    removeWebSearchKey = ::removeWebSearchKey,
    selectMeasurement = ::selectMeasurement,
    saveUnits = ::saveUnits,
    setChatEnabled = ::setChatEnabled,
    saveChat = ::saveChat,
    selectTheme = ::selectTheme,
    setDynamicColour = ::setDynamicColour,
    saveDisplay = ::saveDisplay,
)

/** One scrolling column of settings cards; saves answer in the card that saved. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(R.string.settings_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_back),
                        )
                    }
                },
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
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        horizontal = if (wide) 24.dp else 16.dp,
                        vertical = 16.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when {
                    state.loading -> LoadingState(label = stringResource(R.string.settings_loading))
                    state.loadError != null -> ErrorState(
                        message = state.loadError,
                        onRetry = actions.retry,
                    )
                    else -> {
                        AiProviderCard(state.ai, state.message, actions)
                        CleanerCard(state.cleaner, state.ai.endpoints, state.message, actions)
                        WebSearchCard(state.webSearch, state.message, actions)
                        UnitsCard(state.units, state.message, actions)
                        ChatCard(state.chat, state.message, actions)
                        // Settings → Video import: the import pack card belongs here, below Recipe chat.
                        DisplayCard(state.display, state.message, actions)
                        AboutCard()
                    }
                }
            }
        }
    }
    state.confirm?.let { SettingsConfirmDialog(it, actions) }
    state.signIn?.let { SignInDialog(it, actions) }
}

private val previewAi = AiCardState(
    provider = PROVIDER_CODEX,
    model = "gpt-6-luna",
    modelOptions = listOf("gpt-6-luna", "gpt-6-sol"),
    effort = ReasoningEffort.Low,
    activeProvider = PROVIDER_CODEX,
    codex = ProviderHealth(configured = true, refused = false),
    claude = ProviderHealth(configured = false, refused = false),
    codexModel = "gpt-6-luna",
    endpoints = listOf(
        EndpointSetup(
            id = "local",
            name = "localhost:11434",
            model = "llama3.3",
            keyMasked = "••••",
            defaultModel = "",
            hasWebSearch = false,
            keyRejected = false,
            configured = true,
        ),
    ),
)

private val previewState = SettingsUiState(
    loading = false,
    ai = previewAi,
    cleaner = CleanerCardState(
        provider = "",
        model = "",
        configured = true,
        modelOptions = listOf("gpt-6-luna", "llama3.3"),
    ),
    webSearch = WebSearchCardState(
        provider = "brave",
        savedProvider = "brave",
        savedKeyMasked = "••••5678",
    ),
    units = UnitsCardState(selected = MeasurementSystem.Metric, saved = MeasurementSystem.Metric),
    chat = ChatCardState(enabled = true, saved = true),
    display = DisplayCardState(theme = ThemeMode.System, savedTheme = ThemeMode.System),
)

@Preview(name = "Settings light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Settings dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun SettingsPreview() {
    RecipeTheme(dynamicColor = false) {
        SettingsScreen(state = previewState, actions = SettingsActions())
    }
}

@Preview(name = "Settings loading light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Settings loading dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun SettingsLoadingPreview() {
    RecipeTheme(dynamicColor = false) {
        SettingsScreen(state = SettingsUiState(), actions = SettingsActions())
    }
}

@Preview(name = "Settings error light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Settings error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun SettingsErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        SettingsScreen(
            state = SettingsUiState(loading = false, loadError = GENERIC_FAILURE),
            actions = SettingsActions(),
        )
    }
}

@Preview(name = "Settings sign-in light", showBackground = true, widthDp = 411, heightDp = 891)
@Preview(
    name = "Settings sign-in dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 891,
)
@Composable
private fun SettingsSignInPreview() {
    RecipeTheme(dynamicColor = false) {
        SettingsScreen(
            state = previewState.copy(
                signIn = SignInState.Codex(
                    userCode = "ABCD-EFGH",
                    verificationUrl = "https://auth.openai.com/codex/device",
                ),
            ),
            actions = SettingsActions(),
        )
    }
}
