package com.reciperepository.app.ui.onboarding

import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.AiSetupSnapshot
import com.reciperepository.app.ai.flow.ClaudeSignIn
import com.reciperepository.app.ai.flow.CodexSignIn
import com.reciperepository.app.domain.trimUnicode

/** First-run onboarding sits over the library; a Settings reopen is a normal route. */
enum class OnboardingMode { FirstRun, Reopen }

/** The four progressive steps: welcome, pick a provider, connect it, finish. */
enum class OnboardingStep { Welcome, Provider, Connect, Done }

enum class OnboardingProvider { Codex, Claude, Api }

/**
 * The non-secret resume point stored in `app_settings` while setup is paused.
 * It is plain provider metadata (never a key or credential), so a killed
 * process or a Settings reopen can continue where the cook left off.
 */
data class OnboardingChoice(
    val provider: OnboardingProvider,
    val apiPresetKey: String = ProviderPresets.all.first().key,
) {
    fun encode(): String = when (provider) {
        OnboardingProvider.Codex -> "pi"
        OnboardingProvider.Claude -> "claude"
        OnboardingProvider.Api -> "api:$apiPresetKey"
    }

    companion object {
        fun decode(raw: String?): OnboardingChoice? {
            val value = raw?.trimUnicode().orEmpty()
            return when {
                value == "pi" -> OnboardingChoice(OnboardingProvider.Codex)
                value == "claude" -> OnboardingChoice(OnboardingProvider.Claude)
                value.startsWith("api:") -> {
                    val key = value.removePrefix("api:")
                    val preset = ProviderPresets.byKey(key) ?: return null
                    OnboardingChoice(OnboardingProvider.Api, preset.key)
                }
                else -> null
            }
        }
    }
}

/** A failure shown inline in the connect step. Fixed wording lives in string resources. */
sealed interface OnboardingFailure {
    data object CodexExpired : OnboardingFailure

    data object CodexCheckFailed : OnboardingFailure

    data object CodexFailed : OnboardingFailure

    data object ClaudeCodeMissing : OnboardingFailure

    data object ClaudeExpired : OnboardingFailure

    /** A message already fit for the reader (server wording or [Throwable.userMessage]). */
    data class Message(val text: String) : OnboardingFailure
}

/** The Codex device-code flow's inline state. */
sealed interface CodexFlow {
    data object Idle : CodexFlow

    data object Starting : CodexFlow

    data class Waiting(val signIn: CodexSignIn) : CodexFlow

    data class Failed(val failure: OnboardingFailure) : CodexFlow
}

/** The Claude copy-code flow's inline state; the pasted code stays in SecretInputs. */
data class ClaudeFlow(
    val signIn: ClaudeSignIn? = null,
    val connecting: Boolean = false,
    val failure: OnboardingFailure? = null,
)

/** The API-key form; its key lives only in SecretInputs, the rest is ordinary UI state. */
data class ApiFlow(
    val presetKey: String = ProviderPresets.all.first().key,
    val baseUrl: String = "",
    val model: String = "",
    val busy: Boolean = false,
    val failure: OnboardingFailure? = null,
)

/**
 * What the success step celebrates. [name] is the saved endpoint name for an
 * API provider (for example "OpenRouter" or "localhost:11434"); subscription
 * providers use their own localized label in the UI.
 */
data class ConnectedProvider(val provider: OnboardingProvider, val name: String = "")

enum class OnboardingExit { Skipped, Completed }

/** Everything the onboarding UI draws; no secret input ever belongs here. */
data class OnboardingUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val mode: OnboardingMode = OnboardingMode.FirstRun,
    val step: OnboardingStep = OnboardingStep.Welcome,
    val provider: OnboardingProvider? = null,
    val codex: CodexFlow = CodexFlow.Idle,
    val claude: ClaudeFlow = ClaudeFlow(),
    val api: ApiFlow = ApiFlow(),
    val codexConnected: Boolean = false,
    val claudeConnected: Boolean = false,
    val apiConnected: Boolean = false,
    val connected: ConnectedProvider? = null,
    val exit: OnboardingExit? = null,
)

/** Whether any of the account's providers can already generate (or at least has a saved login). */
internal fun AiSetupSnapshot.hasConnectedProvider(): Boolean =
    codex.configured || claude.configured || endpoints.any { it.configured }
