package com.reciperepository.app.ui.settings

import androidx.compose.foundation.text.input.TextFieldState
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.ClaudeSignIn
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.ai.flow.ProviderHealth
import com.reciperepository.app.data.repo.DisplaySettings
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.domain.ReasoningEffort

/** A fixed result of a Settings action, shown once in a snackbar. */
enum class SettingsNotice {
    SettingsSaved,
    ProviderAdded,
    ProviderRemoved,
    Disconnected,
    ClaudeConnected,
    CodexConnected,
    CodexLoginWorks,
    ClaudeLoginWorks,
    EndpointKeyWorks,
    CleanerSaved,
    UnitsSaved,
    ChatSaved,
    DisplaySaved,
    SearchKeySaved,
    SearchKeyRemoved,
    LoginRefused,
    LoginCheckFailed,
}

/** One card's result: a known notice, or a failure that already carries the server's wording. */
sealed interface SettingsMessage {
    data class Notice(val notice: SettingsNotice) : SettingsMessage

    data class Failed(val text: String) : SettingsMessage
}

/** Confirmation a destructive button asks for first. */
sealed interface SettingsConfirm {
    data class RemoveEndpoint(val id: String, val name: String) : SettingsConfirm

    data class Disconnect(val provider: String) : SettingsConfirm
}

/** A failure inside a sign-in flow, shown in its dialog. */
enum class SignInError { CodexExpired, CodexCheckFailed, CodexFailed, ClaudeCodeMissing, ClaudeExpired }

/** A subscription sign-in being shown, as a dialog over Settings. */
sealed interface SignInState {
    data object Starting : SignInState

    data class Codex(
        val userCode: String,
        val verificationUrl: String,
        val error: SignInError? = null,
        val errorText: String? = null,
    ) : SignInState

    data class Claude(
        val signIn: ClaudeSignIn,
        val error: SignInError? = null,
        val errorText: String? = null,
    ) : SignInState
}

/** A form submit that is running, so its button waits instead of submitting twice. */
enum class Busy { AddEndpoint, SearchKey, ClaudeExchange, LoginCheck }

/** The "Add a provider with an API key" form; its key lives in [SecretInputs]. */
data class NewEndpoint(
    val presetKey: String = ProviderPresets.all.first().key,
    val baseUrl: String = "",
    val model: String = "",
)

/**
 * The text of the three secret fields Settings asks for. It is Compose text
 * state, not saved state, so an Activity recreation keeps it and process death
 * does not: keys and pasted codes must never enter a saved-state Bundle.
 */
class SecretInputs {
    val endpointKey = TextFieldState()
    val webSearchKey = TextFieldState()
    val claudeCode = TextFieldState()
}

/** The AI provider card: the saved choice, its statuses, and the add form. */
data class AiCardState(
    val provider: String = PROVIDER_CODEX,
    val model: String = "",
    val modelOptions: List<String> = emptyList(),
    val effort: ReasoningEffort = ReasoningEffort.Low,
    val codex: ProviderHealth = ProviderHealth(configured = false, refused = false),
    val claude: ProviderHealth = ProviderHealth(configured = false, refused = false),
    val codexModel: String = "",
    val claudeModel: String = "",
    val endpoints: List<EndpointSetup> = emptyList(),
    val newEndpoint: NewEndpoint = NewEndpoint(),
)

/** The saved model each provider generates with. */
fun AiCardState.modelFor(provider: String): String =
    modelFor(provider, codexModel, claudeModel, endpoints)

private fun modelFor(
    provider: String,
    codexModel: String,
    claudeModel: String,
    endpoints: List<EndpointSetup>,
): String = when (provider) {
    PROVIDER_CODEX -> codexModel
    PROVIDER_CLAUDE -> claudeModel
    else -> endpoints.firstOrNull { it.id == provider }?.model.orEmpty()
}

fun AiCardState.healthFor(provider: String): ProviderHealth = when (provider) {
    PROVIDER_CODEX -> codex
    PROVIDER_CLAUDE -> claude
    else -> endpoints.firstOrNull { it.id == provider }
        ?.let { ProviderHealth(it.configured, it.keyRejected) }
        ?: ProviderHealth(configured = false, refused = false)
}

data class CleanerCardState(
    /** "" follows the active AI provider. */
    val provider: String = "",
    val model: String = "",
    val configured: Boolean = false,
    val modelOptions: List<String> = emptyList(),
)

data class WebSearchCardState(
    /** The picker's draft provider. */
    val provider: String = ProviderPresets.webSearch.first().key,
    val savedProvider: String = "",
    val savedKeyMasked: String = "",
)

data class SettingsUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val ai: AiCardState = AiCardState(),
    val cleaner: CleanerCardState = CleanerCardState(),
    val webSearch: WebSearchCardState = WebSearchCardState(),
    val units: MeasurementSystem = MeasurementSystem.Source,
    val chatEnabled: Boolean = true,
    val display: DisplaySettings = DisplaySettings(),
    val syncHub: String? = null,
    val message: SettingsMessage? = null,
    val busy: Busy? = null,
    val confirm: SettingsConfirm? = null,
    val signIn: SignInState? = null,
)
