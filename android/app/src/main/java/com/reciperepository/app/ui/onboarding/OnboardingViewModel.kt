package com.reciperepository.app.ui.onboarding

import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.AiSetup
import com.reciperepository.app.ai.flow.AiSetupSnapshot
import com.reciperepository.app.ai.flow.ClaudeExchange
import com.reciperepository.app.ai.flow.CodexPoll
import com.reciperepository.app.ai.flow.CodexSignIn
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.ui.settings.SecretInputs
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Drives the guided AI provider setup. It only orchestrates the existing
 * [AiSetup] operations (no credential logic or storage of its own); keys and
 * pasted codes stay in [SecretInputs] so process death forgets them, and only
 * non-secret provider metadata is remembered for resuming.
 *
 * Starting points:
 * - First run with no saved choice starts at Welcome.
 * - A saved [OnboardingChoice] resumes at Connect with that provider (a fresh
 *   Codex/Claude flow starts; the API form keeps its preset only).
 * - Reopening from Settings with no saved choice starts at Provider, with the
 *   active provider preselected for convenience.
 */
class OnboardingViewModel(
    private val setup: AiSetup,
    private val settings: SettingsRepository,
    private val mode: OnboardingMode,
) : ViewModel() {

    private val _state = MutableStateFlow(OnboardingUiState(mode = mode))
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    /** Keys and codes for one session, never in saved state or [OnboardingUiState]. */
    val secrets = SecretInputs()

    private var flowJob: Job? = null
    private var choiceJob: Job? = null

    init {
        load()
    }

    fun retryLoad() {
        if (_state.value.loading) return
        cancelFlows()
        clearSecrets()
        _state.update {
            it.copy(
                loading = true,
                loadError = null,
                codex = CodexFlow.Idle,
                claude = ClaudeFlow(),
                api = it.api.copy(busy = false, failure = null),
            )
        }
        load()
    }

    private fun load() {
        viewModelScope.launch {
            try {
                val snapshot = setup.snapshot()
                val saved = OnboardingChoice.decode(settings.aiOnboardingChoice())
                val initialProvider = saved?.provider
                    ?: if (mode == OnboardingMode.Reopen) activeProvider(snapshot) else null
                val initialStep = when {
                    saved != null -> OnboardingStep.Connect
                    mode == OnboardingMode.Reopen -> OnboardingStep.Provider
                    else -> OnboardingStep.Welcome
                }
                val preset = saved?.apiPresetKey
                    ?: if (mode == OnboardingMode.Reopen && initialProvider == OnboardingProvider.Api) {
                        activePreset(snapshot)
                    } else {
                        defaultPreset()
                    }
                _state.update { current ->
                    current.copy(
                        loading = false,
                        loadError = null,
                        step = initialStep,
                        provider = initialProvider,
                        codex = CodexFlow.Idle,
                        claude = ClaudeFlow(),
                        api = current.api.copy(presetKey = preset),
                        codexConnected = snapshot.codex.configured,
                        claudeConnected = snapshot.claude.configured,
                        apiConnected = snapshot.endpoints.any { it.configured },
                        connected = null,
                        exit = null,
                    )
                }
                if (saved != null) {
                    when (saved.provider) {
                        OnboardingProvider.Codex -> startCodexSignIn()
                        OnboardingProvider.Claude -> startClaudeSignIn()
                        OnboardingProvider.Api -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, loadError = e.userMessage()) }
            }
        }
    }

    fun getStarted() {
        if (_state.value.step != OnboardingStep.Welcome) return
        _state.update { it.copy(step = OnboardingStep.Provider) }
    }

    fun selectProvider(provider: OnboardingProvider) {
        val current = _state.value
        if (current.step != OnboardingStep.Provider || current.provider == provider) return
        _state.update { it.copy(provider = provider) }
    }

    fun continueFromProvider() {
        val current = _state.value
        val provider = current.provider ?: return
        if (current.step != OnboardingStep.Provider) return
        cancelFlows()
        clearSecrets()
        _state.update {
            it.copy(
                step = OnboardingStep.Connect,
                codex = CodexFlow.Idle,
                claude = ClaudeFlow(),
                api = it.api.copy(busy = false, failure = null),
                exit = null,
            )
        }
        persistChoice(OnboardingChoice(provider, _state.value.api.presetKey))
        when (provider) {
            OnboardingProvider.Codex -> startCodexSignIn()
            OnboardingProvider.Claude -> startClaudeSignIn()
            OnboardingProvider.Api -> Unit
        }
    }

    /** Moves back one internal step, cancelling any in-flight sign-in. */
    fun back() {
        when (_state.value.step) {
            OnboardingStep.Connect -> {
                cancelFlows()
                clearSecrets()
                clearPersistedChoice()
                _state.update {
                    it.copy(
                        step = OnboardingStep.Provider,
                        codex = CodexFlow.Idle,
                        claude = ClaudeFlow(),
                        api = it.api.copy(busy = false, failure = null),
                    )
                }
            }
            OnboardingStep.Provider -> if (_state.value.mode == OnboardingMode.FirstRun) {
                _state.update { it.copy(step = OnboardingStep.Welcome) }
            }
            else -> Unit
        }
    }

    /**
     * "Do this later": remembers that onboarding was seen and keeps the saved
     * provider choice so reopening from Settings can resume it.
     */
    fun skip() {
        if (_state.value.exit != null) return
        leave()
        viewModelScope.launch {
            persistDone()
            _state.update { if (it.exit == null) it.copy(exit = OnboardingExit.Skipped) else it }
        }
    }

    /** Finishes from the success step, clearing the resume point. */
    fun finish() {
        if (_state.value.exit != null) return
        leave()
        choiceJob?.cancel()
        viewModelScope.launch {
            persistDone()
            bestEffort { settings.clearAiOnboardingChoice() }
            _state.update { if (it.exit == null) it.copy(exit = OnboardingExit.Completed) else it }
        }
    }

    fun setUpAnotherProvider() {
        if (_state.value.step != OnboardingStep.Done) return
        cancelFlows()
        clearSecrets()
        _state.update {
            it.copy(
                step = OnboardingStep.Provider,
                provider = it.connected?.provider ?: it.provider,
                connected = null,
                codex = CodexFlow.Idle,
                claude = ClaudeFlow(),
                api = it.api.copy(busy = false, failure = null),
                exit = null,
            )
        }
    }

    fun exitHandled() {
        _state.update { it.copy(exit = null) }
    }

    fun startCodexSignIn() {
        val current = _state.value
        if (current.step != OnboardingStep.Connect || current.provider != OnboardingProvider.Codex) return
        cancelFlows()
        _state.update { it.copy(codex = CodexFlow.Starting) }
        flowJob = viewModelScope.launch {
            val signIn = try {
                setup.startCodex()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failConnect(OnboardingProvider.Codex, OnboardingFailure.Message(e.userMessage()))
                return@launch
            }
            val now = _state.value
            if (now.step != OnboardingStep.Connect || now.provider != OnboardingProvider.Codex) return@launch
            _state.update { it.copy(codex = CodexFlow.Waiting(signIn)) }
            pollCodex(signIn)
        }
    }

    fun startClaudeSignIn() {
        val current = _state.value
        if (current.step != OnboardingStep.Connect || current.provider != OnboardingProvider.Claude) return
        cancelFlows()
        secrets.claudeCode.clearText()
        val flow = try {
            ClaudeFlow(signIn = setup.startClaude())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ClaudeFlow(failure = OnboardingFailure.Message(e.userMessage()))
        }
        _state.update { it.copy(claude = flow) }
    }

    fun connectClaude() {
        val current = _state.value
        if (current.step != OnboardingStep.Connect || current.provider != OnboardingProvider.Claude) return
        val signIn = current.claude.signIn ?: return
        if (current.claude.connecting) return
        _state.update { it.copy(claude = it.claude.copy(connecting = true, failure = null)) }
        cancelFlows()
        flowJob = viewModelScope.launch {
            val result = try {
                setup.exchangeClaude(signIn, secrets.claudeCode.text.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failConnect(OnboardingProvider.Claude, OnboardingFailure.Message(e.userMessage()))
                return@launch
            }
            when (result) {
                ClaudeExchange.Complete -> {
                    secrets.claudeCode.clearText()
                    finishSubscription(OnboardingProvider.Claude, PROVIDER_CLAUDE)
                }
                ClaudeExchange.MissingCode ->
                    failConnect(OnboardingProvider.Claude, OnboardingFailure.ClaudeCodeMissing)
                ClaudeExchange.Expired ->
                    failConnect(OnboardingProvider.Claude, OnboardingFailure.ClaudeExpired)
                is ClaudeExchange.Failed ->
                    failConnect(OnboardingProvider.Claude, OnboardingFailure.Message(result.message))
            }
        }
    }

    fun selectApiPreset(key: String) {
        val preset = ProviderPresets.byKey(key) ?: return
        val current = _state.value
        if (current.step != OnboardingStep.Connect || current.provider != OnboardingProvider.Api) return
        if (current.api.presetKey == preset.key && current.api.failure == null) return
        _state.update { it.copy(api = it.api.copy(presetKey = preset.key, failure = null)) }
        persistChoice(OnboardingChoice(OnboardingProvider.Api, preset.key))
    }

    fun updateApiBaseUrl(value: String) {
        _state.update { current ->
            if (current.step == OnboardingStep.Connect && current.provider == OnboardingProvider.Api) {
                current.copy(api = current.api.copy(baseUrl = value, failure = null))
            } else {
                current
            }
        }
    }

    fun updateApiModel(value: String) {
        _state.update { current ->
            if (current.step == OnboardingStep.Connect && current.provider == OnboardingProvider.Api) {
                current.copy(api = current.api.copy(model = value, failure = null))
            } else {
                current
            }
        }
    }

    fun connectApi() {
        val current = _state.value
        if (current.step != OnboardingStep.Connect || current.provider != OnboardingProvider.Api ||
            current.api.busy
        ) {
            return
        }
        val form = current.api
        _state.update { it.copy(api = it.api.copy(busy = true, failure = null)) }
        cancelFlows()
        flowJob = viewModelScope.launch {
            val id = try {
                setup.addEndpoint(form.presetKey, form.baseUrl, secrets.endpointKey.text.toString(), form.model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failConnect(OnboardingProvider.Api, OnboardingFailure.Message(e.userMessage()))
                return@launch
            }
            secrets.endpointKey.clearText()
            val name = try {
                setup.snapshot().endpoints.firstOrNull { it.id == id }?.name
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: ProviderPresets.byKey(form.presetKey)?.label.orEmpty()
            completeConnection(OnboardingProvider.Api, name)
        }
    }

    private suspend fun pollCodex(signIn: CodexSignIn) {
        var unreachable = 0
        while (true) {
            delay(signIn.intervalMillis)
            when (val result = setup.pollCodex(signIn)) {
                CodexPoll.Pending -> unreachable = 0
                CodexPoll.Complete -> {
                    finishSubscription(OnboardingProvider.Codex, PROVIDER_CODEX)
                    return
                }
                CodexPoll.Expired -> {
                    failConnect(OnboardingProvider.Codex, OnboardingFailure.CodexExpired)
                    return
                }
                CodexPoll.Unreachable -> {
                    unreachable += 1
                    if (unreachable >= CODEX_POLL_FAILURES) {
                        failConnect(OnboardingProvider.Codex, OnboardingFailure.CodexCheckFailed)
                        return
                    }
                }
                is CodexPoll.Failed -> {
                    failConnect(
                        OnboardingProvider.Codex,
                        if (result.message.isBlank()) OnboardingFailure.CodexFailed
                        else OnboardingFailure.Message(result.message),
                    )
                    return
                }
            }
        }
    }

    /**
     * Makes the newly connected subscription the active provider with its
     * saved model (blank keeps the default), then lands on the success step.
     */
    private suspend fun finishSubscription(provider: OnboardingProvider, providerValue: String) {
        try {
            val effort = setup.snapshot().effort
            setup.saveAiSettings(providerValue, "", effort)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failConnect(provider, OnboardingFailure.Message(e.userMessage()))
            return
        }
        completeConnection(provider, "")
    }

    private suspend fun completeConnection(provider: OnboardingProvider, name: String) {
        if (_state.value.step != OnboardingStep.Connect || _state.value.provider != provider) return
        choiceJob?.cancel()
        persistDone()
        bestEffort { settings.clearAiOnboardingChoice() }
        val snapshot = try {
            setup.snapshot()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        _state.update { current ->
            current.copy(
                step = OnboardingStep.Done,
                provider = provider,
                connected = ConnectedProvider(provider, name),
                codex = CodexFlow.Idle,
                claude = ClaudeFlow(),
                api = current.api.copy(busy = false, failure = null),
                codexConnected = snapshot?.codex?.configured ?: current.codexConnected,
                claudeConnected = snapshot?.claude?.configured ?: current.claudeConnected,
                apiConnected = snapshot?.endpoints?.any { it.configured } ?: current.apiConnected,
                exit = null,
            )
        }
    }

    private fun failConnect(provider: OnboardingProvider, failure: OnboardingFailure) {
        _state.update { current ->
            if (current.step != OnboardingStep.Connect || current.provider != provider) {
                current
            } else {
                when (provider) {
                    OnboardingProvider.Codex -> current.copy(codex = CodexFlow.Failed(failure))
                    OnboardingProvider.Claude -> current.copy(
                        claude = current.claude.copy(connecting = false, failure = failure),
                    )
                    OnboardingProvider.Api -> current.copy(
                        api = current.api.copy(busy = false, failure = failure),
                    )
                }
            }
        }
    }

    private fun persistChoice(choice: OnboardingChoice) {
        choiceJob?.cancel()
        choiceJob = viewModelScope.launch {
            bestEffort { settings.setAiOnboardingChoice(choice.encode()) }
        }
    }

    private fun clearPersistedChoice() {
        choiceJob?.cancel()
        choiceJob = viewModelScope.launch {
            bestEffort { settings.clearAiOnboardingChoice() }
        }
    }

    private suspend fun persistDone() {
        bestEffort { settings.setAiOnboardingDone(true) }
    }

    private fun leave() {
        cancelFlows()
        clearSecrets()
    }

    private fun cancelFlows() {
        flowJob?.cancel()
        flowJob = null
    }

    private fun clearSecrets() {
        secrets.endpointKey.clearText()
        secrets.claudeCode.clearText()
    }

    private fun activeProvider(snapshot: AiSetupSnapshot): OnboardingProvider = when (snapshot.provider) {
        PROVIDER_CODEX -> OnboardingProvider.Codex
        PROVIDER_CLAUDE -> OnboardingProvider.Claude
        else -> OnboardingProvider.Api
    }

    private fun activePreset(snapshot: AiSetupSnapshot): String {
        val endpoint = snapshot.endpoints.firstOrNull { it.id == snapshot.provider } ?: return defaultPreset()
        return ProviderPresets.all.firstOrNull { preset ->
            preset.defaultModel == endpoint.defaultModel &&
                ProviderPresets.endpointHasWebSearch(preset.spec, preset.baseUrl) == endpoint.hasWebSearch
        }?.key ?: defaultPreset()
    }

    private fun defaultPreset(): String = ProviderPresets.all.first().key

    private companion object {
        /** The server's page gives up after four failed status checks. */
        const val CODEX_POLL_FAILURES = 4
    }
}

/** A storage failure should not strand the cook inside onboarding; cancellation still propagates. */
private suspend fun bestEffort(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The next launch re-checks connectivity, so a missed preference write heals itself.
    }
}
