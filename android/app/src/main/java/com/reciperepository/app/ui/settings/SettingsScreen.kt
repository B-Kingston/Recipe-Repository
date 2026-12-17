package com.reciperepository.app.ui.settings

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.ai.flow.ProviderHealth
import com.reciperepository.app.data.repo.DisplaySettings
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.navPillContentBottom
import com.reciperepository.app.ui.components.speckleBackground
import com.reciperepository.app.ui.theme.RecipeTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/** The settings' user actions, passed down from the navigation host. */
class SettingsActions(
    val onOpenUrl: (String) -> Unit = {},
    val onOpenLibraryData: () -> Unit = {},
    val retry: () -> Unit = {},
    val messageShown: (SettingsMessage) -> Unit = {},
    val selectProvider: (String) -> Unit = {},
    val updateModel: (String) -> Unit = {},
    val saveModel: () -> Unit = {},
    val pickModel: (String) -> Unit = {},
    val selectEffort: (ReasoningEffort) -> Unit = {},
    val checkLogin: (String) -> Unit = {},
    val startCodex: () -> Unit = {},
    val startClaude: () -> Unit = {},
    val dismissSignIn: () -> Unit = {},
    val connectClaude: () -> Unit = {},
    val askRemoveEndpoint: (String) -> Unit = {},
    val askDisconnect: (String) -> Unit = {},
    val confirm: () -> Unit = {},
    val dismissConfirm: () -> Unit = {},
    val updateNewEndpoint: ((NewEndpoint) -> NewEndpoint) -> Unit = {},
    val addEndpoint: () -> Unit = {},
    val selectCleanerProvider: (String) -> Unit = {},
    val updateCleanerModel: (String) -> Unit = {},
    val saveCleanerModel: (String) -> Unit = {},
    val selectWebSearchProvider: (String) -> Unit = {},
    val saveWebSearchKey: () -> Unit = {},
    val removeWebSearchKey: () -> Unit = {},
    val selectMeasurement: (MeasurementSystem) -> Unit = {},
    val setChatEnabled: (Boolean) -> Unit = {},
    val selectTheme: (ThemeMode) -> Unit = {},
    val setDynamicColour: (Boolean) -> Unit = {},
    val openAiGuide: () -> Unit = {},
    val openSync: () -> Unit = {},
)

@Composable
fun SettingsRoute(
    onOpenUrl: (String) -> Unit,
    onOpenLibraryData: () -> Unit,
    onOpenAiGuide: () -> Unit = {},
    onOpenSync: () -> Unit = {},
) {
    val viewModel = appViewModel { container, _ ->
        SettingsViewModel(container.aiSetup, container.settings, container.syncEngine)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, onOpenUrl, onOpenLibraryData, onOpenAiGuide, onOpenSync) {
        viewModel.actions(onOpenUrl, onOpenLibraryData, onOpenAiGuide, onOpenSync)
    }
    SettingsScreen(state = state, actions = actions, secrets = viewModel.secrets)
}

internal fun SettingsViewModel.actions(
    onOpenUrl: (String) -> Unit,
    onOpenLibraryData: () -> Unit,
    onOpenAiGuide: () -> Unit = {},
    onOpenSync: () -> Unit = {},
): SettingsActions = SettingsActions(
    onOpenUrl = onOpenUrl,
    onOpenLibraryData = onOpenLibraryData,
    retry = ::retry,
    messageShown = ::messageShown,
    selectProvider = ::selectProvider,
    updateModel = ::updateModel,
    saveModel = ::saveModel,
    pickModel = ::pickModel,
    selectEffort = ::selectEffort,
    checkLogin = ::checkLogin,
    startCodex = ::startCodexSignIn,
    startClaude = ::startClaudeSignIn,
    dismissSignIn = ::dismissSignIn,
    connectClaude = ::connectClaude,
    askRemoveEndpoint = ::askRemoveEndpoint,
    askDisconnect = ::askDisconnect,
    confirm = ::confirm,
    dismissConfirm = ::dismissConfirm,
    updateNewEndpoint = ::updateNewEndpoint,
    addEndpoint = ::addEndpoint,
    selectCleanerProvider = ::selectCleanerProvider,
    updateCleanerModel = ::updateCleanerModel,
    saveCleanerModel = ::saveCleanerModel,
    selectWebSearchProvider = ::selectWebSearchProvider,
    saveWebSearchKey = ::saveWebSearchKey,
    removeWebSearchKey = ::removeWebSearchKey,
    selectMeasurement = ::selectMeasurement,
    setChatEnabled = ::setChatEnabled,
    selectTheme = ::selectTheme,
    setDynamicColour = ::setDynamicColour,
    openAiGuide = onOpenAiGuide,
    openSync = onOpenSync,
)

/** One scrolling column of settings cards; results appear once in a snackbar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
    secrets: SecretInputs = remember { SecretInputs() },
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val context = LocalContext.current
    val message by rememberUpdatedState(state.message)
    LaunchedEffect(Unit) {
        // The newest result replaces the showing one, so a choice confirms as it is made.
        snapshotFlow { message }
            .filterNotNull()
            .collectLatest { shown ->
                actions.messageShown(shown)
                snackbars.showSnackbar(settingsMessageText(context, shown))
            }
    }
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = stringResource(R.string.settings_title),
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = {
            SnackbarHost(snackbars, modifier = Modifier.padding(bottom = navPillContentBottom())) { data ->
                Snackbar(data, modifier = Modifier.testTag("settings-snackbar"))
            }
        },
        // The cards scroll under the navigation bar and the nav pill; the column pads its end.
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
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
                        start = if (wide) 24.dp else 16.dp,
                        end = if (wide) 24.dp else 16.dp,
                        top = 16.dp,
                        bottom = 16.dp + navPillContentBottom(),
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
                        AiProviderCard(state.ai, state.busy, secrets.endpointKey, actions)
                        AiSetupGuideCard(actions)
                        CleanerCard(state.cleaner, state.ai.endpoints, actions)
                        WebSearchCard(state.webSearch, state.busy, secrets.webSearchKey, actions)
                        UnitsCard(state.units, actions)
                        ChatCard(state.chatEnabled, actions)
                        SyncCard(state.syncHub, actions)
                        // Settings → Video import: the import pack card belongs here, below Recipe chat.
                        DisplayCard(state.display, actions)
                        LibraryDataCard(actions)
                        AboutCard()
                    }
                }
            }
        }
    }
    state.confirm?.let { SettingsConfirmDialog(it, actions) }
    state.signIn?.let { SignInDialog(it, state.busy, secrets.claudeCode, actions) }
}

private fun settingsMessageText(context: Context, message: SettingsMessage): String = when (message) {
    is SettingsMessage.Notice -> context.getString(message.notice.textRes)
    is SettingsMessage.Failed -> message.text
}

private val SettingsNotice.textRes: Int
    get() = when (this) {
        SettingsNotice.SettingsSaved -> R.string.notice_settings_saved
        SettingsNotice.ProviderAdded -> R.string.notice_provider_added
        SettingsNotice.ProviderRemoved -> R.string.notice_provider_removed
        SettingsNotice.Disconnected -> R.string.notice_disconnected
        SettingsNotice.ClaudeConnected -> R.string.notice_claude_connected
        SettingsNotice.CodexConnected -> R.string.notice_codex_connected
        SettingsNotice.CodexLoginWorks -> R.string.notice_codex_login_works
        SettingsNotice.ClaudeLoginWorks -> R.string.notice_claude_login_works
        SettingsNotice.EndpointKeyWorks -> R.string.notice_endpoint_key_works
        SettingsNotice.CleanerSaved -> R.string.notice_cleaner_saved
        SettingsNotice.UnitsSaved -> R.string.notice_units_saved
        SettingsNotice.ChatSaved -> R.string.notice_chat_saved
        SettingsNotice.DisplaySaved -> R.string.notice_display_saved
        SettingsNotice.SearchKeySaved -> R.string.notice_web_search_saved
        SettingsNotice.SearchKeyRemoved -> R.string.notice_web_search_removed
        SettingsNotice.LoginRefused -> R.string.settings_error_login_refused
        SettingsNotice.LoginCheckFailed -> R.string.settings_error_login_check_failed
    }

private val previewAi = AiCardState(
    provider = PROVIDER_CODEX,
    model = "gpt-6-luna",
    modelOptions = listOf("gpt-6-luna", "gpt-6-sol"),
    effort = ReasoningEffort.Low,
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
    units = MeasurementSystem.Metric,
    chatEnabled = true,
    display = DisplaySettings(themeMode = ThemeMode.System),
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
