package com.reciperepository.app.ui.settings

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
import com.reciperepository.app.ai.flow.LoginCheck
import com.reciperepository.app.data.repo.DisplaySettings
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.data.repo.maskKey
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.trimUnicode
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
 * Settings' state and actions. Choices save as they change and report through
 * one snackbar; typed forms submit from the card that holds them. Every save
 * mirrors one of the server's settings handlers.
 */
class SettingsViewModel(
    private val setup: AiSetup,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    private var modelJob: Job? = null
    private var cleanerModelsJob: Job? = null
    private var signInJob: Job? = null

    init {
        loadAll()
    }

    fun retry() {
        _state.update { it.copy(loading = true, loadError = null) }
        loadAll()
    }

    fun messageShown(message: SettingsMessage) {
        _state.update { if (it.message == message) it.copy(message = null) else it }
    }

    fun selectProvider(provider: String) {
        val ai = _state.value.ai
        if (provider != ai.provider) persistAi(provider, ai.modelFor(provider), ai.effort)
    }

    /** Records a typed model; the card's Save action commits it. */
    fun updateModel(model: String) {
        _state.update { it.copy(ai = it.ai.copy(model = model)) }
    }

    /** Saves the current model, for the endpoint fields' Done key and Save icon. */
    fun saveModel() {
        val ai = _state.value.ai
        val subscription = ai.provider == PROVIDER_CODEX || ai.provider == PROVIDER_CLAUDE
        if (subscription || ai.model.isNotBlank()) persistAi(ai.provider, ai.model, ai.effort)
    }

    fun pickModel(model: String) {
        val ai = _state.value.ai
        if (model != ai.model) {
            _state.update { it.copy(ai = it.ai.copy(model = model)) }
            persistAi(ai.provider, model, ai.effort)
        }
    }

    fun selectEffort(effort: ReasoningEffort) {
        val ai = _state.value.ai
        if (effort != ai.effort) persistAi(ai.provider, ai.model, effort)
    }

    /** Saves provider, model, and effort together, as the server's one form does. */
    private fun persistAi(provider: String, model: String, effort: ReasoningEffort) = launchAction {
        setup.saveAiSettings(provider, model, effort)
        val providerChanged = provider != _state.value.ai.provider
        _state.update { current ->
            val ai = current.ai
            current.copy(
                ai = ai.copy(
                    provider = provider,
                    model = model,
                    effort = effort,
                    modelOptions = if (providerChanged) emptyList() else ai.modelOptions,
                    codexModel = if (provider == PROVIDER_CODEX) model else ai.codexModel,
                    claudeModel = if (provider == PROVIDER_CLAUDE) model else ai.claudeModel,
                    endpoints = ai.endpoints.map { endpoint ->
                        if (endpoint.id == provider) endpoint.copy(model = model) else endpoint
                    },
                ),
                message = SettingsMessage.Notice(SettingsNotice.SettingsSaved),
            )
        }
        loadModels(provider)
        if (providerChanged && _state.value.cleaner.provider.isEmpty()) {
            val configured = setup.cleanerConfigured()
            _state.update { it.copy(cleaner = it.cleaner.copy(configured = configured)) }
        }
    }

    fun checkLogin(provider: String) = launchAction {
        val notice = when (setup.checkLogin(provider)) {
            LoginCheck.Works -> loginWorksNotice(provider)
            LoginCheck.Refused -> SettingsNotice.LoginRefused
            LoginCheck.Failed -> SettingsNotice.LoginCheckFailed
        }
        refreshAi(notice, selectSavedProvider = false)
    }

    fun updateNewEndpoint(form: NewEndpoint) {
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = form)) }
    }

    fun addEndpoint() = launchAction {
        val form = _state.value.ai.newEndpoint
        setup.addEndpoint(form.presetKey, form.baseUrl, form.apiKey, form.model)
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = NewEndpoint())) }
        refreshAi(SettingsNotice.ProviderAdded, selectSavedProvider = true)
    }

    fun askRemoveEndpoint(id: String) {
        val endpoint = _state.value.ai.endpoints.firstOrNull { it.id == id } ?: return
        _state.update { it.copy(confirm = SettingsConfirm.RemoveEndpoint(id, endpoint.name)) }
    }

    fun askDisconnect(provider: String) {
        _state.update { it.copy(confirm = SettingsConfirm.Disconnect(provider)) }
    }

    fun dismissConfirm() {
        _state.update { it.copy(confirm = null) }
    }

    fun confirm() {
        val confirm = _state.value.confirm ?: return
        _state.update { it.copy(confirm = null) }
        when (confirm) {
            is SettingsConfirm.RemoveEndpoint -> launchAction {
                setup.deleteEndpoint(confirm.id)
                refreshAi(SettingsNotice.ProviderRemoved, selectSavedProvider = true)
            }
            is SettingsConfirm.Disconnect -> launchAction {
                setup.disconnect(confirm.provider)
                refreshAi(SettingsNotice.Disconnected, selectSavedProvider = true)
            }
        }
    }

    fun startCodexSignIn() {
        signInJob?.cancel()
        _state.update { it.copy(signIn = SignInState.Starting(PROVIDER_CODEX)) }
        signInJob = viewModelScope.launch {
            try {
                val signIn = setup.startCodex()
                _state.update {
                    it.copy(signIn = SignInState.Codex(signIn.userCode, signIn.verificationUrl))
                }
                pollCodex(signIn)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(signIn = null) }
                fail(e)
            }
        }
    }

    fun startClaudeSignIn() {
        signInJob?.cancel()
        try {
            _state.update { it.copy(signIn = SignInState.Claude(setup.startClaude())) }
        } catch (e: Exception) {
            _state.update { it.copy(signIn = null) }
            fail(e)
        }
    }

    fun updateClaudeCode(code: String) {
        _state.update { current ->
            val claude = current.signIn as? SignInState.Claude ?: return@update current
            current.copy(signIn = claude.copy(code = code, error = null, errorText = null))
        }
    }

    fun connectClaude() {
        val claude = _state.value.signIn as? SignInState.Claude ?: return
        launchAction {
            when (val result = setup.exchangeClaude(claude.signIn, claude.code)) {
                ClaudeExchange.Complete -> {
                    _state.update { it.copy(signIn = null) }
                    refreshAi(SettingsNotice.ClaudeConnected, selectSavedProvider = false)
                }
                ClaudeExchange.MissingCode -> failClaude(SignInError.ClaudeCodeMissing)
                ClaudeExchange.Expired -> failClaude(SignInError.ClaudeExpired)
                is ClaudeExchange.Failed -> failClaude(text = result.message)
            }
        }
    }

    fun dismissSignIn() {
        signInJob?.cancel()
        signInJob = null
        _state.update { it.copy(signIn = null) }
    }

    fun selectCleanerProvider(provider: String) {
        if (provider == _state.value.cleaner.provider) return
        launchAction {
            setup.saveCleaner(provider, "")
            refreshCleaner()
        }
    }

    fun updateCleanerModel(model: String) {
        _state.update { it.copy(cleaner = it.cleaner.copy(model = model)) }
    }

    fun saveCleanerModel(model: String) = launchAction {
        setup.saveCleaner(_state.value.cleaner.provider, model)
        refreshCleaner()
    }

    fun loadCleanerModels() {
        val source = _state.value.cleaner.provider.ifEmpty { _state.value.ai.provider }
        cleanerModelsJob?.cancel()
        cleanerModelsJob = viewModelScope.launch {
            val options = modelsOrEmpty(source)
            _state.update { current ->
                val stillSource = current.cleaner.provider.ifEmpty { current.ai.provider } == source
                if (!stillSource) {
                    current
                } else {
                    current.copy(
                        cleaner = current.cleaner.copy(
                            modelOptions = withCurrent(options, current.cleaner.model),
                        ),
                    )
                }
            }
        }
    }

    fun selectWebSearchProvider(provider: String) {
        _state.update { it.copy(webSearch = it.webSearch.copy(provider = provider)) }
    }

    fun updateWebSearchKey(key: String) {
        _state.update { it.copy(webSearch = it.webSearch.copy(key = key)) }
    }

    fun saveWebSearchKey() = launchAction {
        val web = _state.value.webSearch
        setup.addWebSearchKey(web.provider, web.key)
        _state.update {
            it.copy(
                webSearch = it.webSearch.copy(
                    savedProvider = web.provider,
                    savedKeyMasked = maskKey(web.key.trimUnicode()),
                    key = "",
                ),
                message = SettingsMessage.Notice(SettingsNotice.SearchKeySaved),
            )
        }
    }

    fun removeWebSearchKey() = launchAction {
        setup.removeWebSearchKey()
        _state.update {
            it.copy(
                webSearch = it.webSearch.copy(savedProvider = "", savedKeyMasked = "", key = ""),
                message = SettingsMessage.Notice(SettingsNotice.SearchKeyRemoved),
            )
        }
    }

    fun selectMeasurement(system: MeasurementSystem) {
        if (system == _state.value.units) return
        launchAction {
            settings.setMeasurementSystem(system)
            _state.update {
                it.copy(units = system, message = SettingsMessage.Notice(SettingsNotice.UnitsSaved))
            }
        }
    }

    fun setChatEnabled(enabled: Boolean) {
        if (enabled == _state.value.chatEnabled) return
        launchAction {
            settings.setRecipeChatEnabled(enabled)
            _state.update {
                it.copy(chatEnabled = enabled, message = SettingsMessage.Notice(SettingsNotice.ChatSaved))
            }
        }
    }

    fun selectTheme(mode: ThemeMode) {
        val display = _state.value.display
        if (mode != display.themeMode) applyDisplay(display.copy(themeMode = mode))
    }

    fun setDynamicColour(enabled: Boolean) {
        val display = _state.value.display
        if (enabled != display.dynamicColour) applyDisplay(display.copy(dynamicColour = enabled))
    }

    private fun applyDisplay(display: DisplaySettings) = launchAction {
        settings.setDisplaySettings(display)
        _state.update {
            it.copy(display = display, message = SettingsMessage.Notice(SettingsNotice.DisplaySaved))
        }
    }

    private fun loadAll() {
        viewModelScope.launch {
            try {
                val snapshot = setup.snapshot()
                val units = settings.measurementSystem()
                val chat = settings.recipeChatEnabled()
                val display = settings.displaySettings()
                _state.update {
                    it.copy(
                        loading = false,
                        loadError = null,
                        ai = snapshot.toCardState(),
                        cleaner = CleanerCardState(
                            provider = snapshot.cleanerProvider,
                            model = snapshot.cleanerModel,
                            configured = snapshot.cleanerConfigured,
                        ),
                        webSearch = WebSearchCardState(
                            provider = snapshot.webSearch.provider.ifEmpty {
                                ProviderPresets.webSearch.first().key
                            },
                            savedProvider = snapshot.webSearch.provider,
                            savedKeyMasked = snapshot.webSearch.keyMasked,
                        ),
                        units = units,
                        chatEnabled = chat,
                        display = display,
                        message = null,
                        confirm = null,
                    )
                }
                loadModels(_state.value.ai.provider)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, loadError = e.userMessage()) }
            }
        }
    }

    /** Refreshes the AI card after a login or endpoint change, keeping the form in place. */
    private suspend fun refreshAi(notice: SettingsNotice, selectSavedProvider: Boolean) {
        val snapshot = setup.snapshot()
        val cleanerSourceChanged = _state.value.cleaner.provider != snapshot.cleanerProvider
        _state.update { current ->
            val ai = current.ai
            current.copy(
                ai = if (selectSavedProvider) {
                    snapshot.toCardState(newEndpoint = ai.newEndpoint)
                } else {
                    ai.copy(
                        codex = snapshot.codex,
                        claude = snapshot.claude,
                        codexModel = snapshot.codexModel,
                        claudeModel = snapshot.claudeModel,
                        endpoints = snapshot.endpoints,
                    )
                },
                cleaner = if (cleanerSourceChanged) {
                    CleanerCardState(
                        provider = snapshot.cleanerProvider,
                        model = snapshot.cleanerModel,
                        configured = snapshot.cleanerConfigured,
                    )
                } else {
                    current.cleaner.copy(configured = snapshot.cleanerConfigured)
                },
                message = SettingsMessage.Notice(notice),
            )
        }
        loadModels(_state.value.ai.provider)
        if (cleanerSourceChanged) loadCleanerModels()
    }

    private suspend fun refreshCleaner() {
        val snapshot = setup.snapshot()
        _state.update {
            it.copy(
                cleaner = CleanerCardState(
                    provider = snapshot.cleanerProvider,
                    model = snapshot.cleanerModel,
                    configured = snapshot.cleanerConfigured,
                ),
                message = SettingsMessage.Notice(SettingsNotice.CleanerSaved),
            )
        }
        loadCleanerModels()
    }

    private fun AiSetupSnapshot.toCardState(newEndpoint: NewEndpoint = NewEndpoint()) = AiCardState(
        provider = provider,
        model = modelFor(provider),
        effort = effort,
        codex = codex,
        claude = claude,
        codexModel = codexModel,
        claudeModel = claudeModel,
        endpoints = endpoints,
        newEndpoint = newEndpoint,
    )

    private fun loadModels(provider: String) {
        modelJob?.cancel()
        modelJob = viewModelScope.launch {
            val options = modelsOrEmpty(provider)
            _state.update { current ->
                if (current.ai.provider != provider) {
                    current
                } else {
                    current.copy(ai = current.ai.copy(modelOptions = withCurrent(options, current.ai.model)))
                }
            }
        }
    }

    private suspend fun modelsOrEmpty(provider: String): List<String> = try {
        setup.models(provider)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun pollCodex(signIn: CodexSignIn) {
        var unreachable = 0
        while (true) {
            delay(signIn.intervalMillis)
            when (val result = setup.pollCodex(signIn)) {
                CodexPoll.Pending -> unreachable = 0
                CodexPoll.Complete -> {
                    _state.update { it.copy(signIn = null) }
                    refreshAi(SettingsNotice.CodexConnected, selectSavedProvider = false)
                    return
                }
                CodexPoll.Expired -> {
                    failCodex(SignInError.CodexExpired)
                    return
                }
                CodexPoll.Unreachable -> {
                    unreachable += 1
                    if (unreachable >= CODEX_POLL_FAILURES) {
                        failCodex(SignInError.CodexCheckFailed)
                        return
                    }
                }
                is CodexPoll.Failed -> {
                    failCodex(
                        if (result.message.isBlank()) SignInError.CodexFailed else null,
                        result.message.takeIf { it.isNotBlank() },
                    )
                    return
                }
            }
        }
    }

    private fun failCodex(error: SignInError? = null, text: String? = null) {
        _state.update { current ->
            val codex = current.signIn as? SignInState.Codex ?: return@update current
            current.copy(signIn = codex.copy(error = error, errorText = text))
        }
    }

    private fun failClaude(error: SignInError? = null, text: String? = null) {
        _state.update { current ->
            val claude = current.signIn as? SignInState.Claude ?: return@update current
            current.copy(signIn = claude.copy(error = error, errorText = text))
        }
    }

    private fun launchAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    private fun fail(error: Throwable) {
        _state.update { it.copy(message = SettingsMessage.Failed(error.userMessage())) }
    }

    private fun loginWorksNotice(provider: String): SettingsNotice = when (provider) {
        PROVIDER_CODEX -> SettingsNotice.CodexLoginWorks
        PROVIDER_CLAUDE -> SettingsNotice.ClaudeLoginWorks
        else -> SettingsNotice.EndpointKeyWorks
    }

    private companion object {
        /** The server's page gives up after four failed status checks. */
        const val CODEX_POLL_FAILURES = 4
    }
}

/** The discovered list with the saved model kept first when discovery lost it. */
private fun withCurrent(values: List<String>, current: String): List<String> =
    if (current.isNotBlank() && current !in values) listOf(current) + values else values
