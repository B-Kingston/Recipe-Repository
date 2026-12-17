package com.reciperepository.app.ui.settings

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
import com.reciperepository.app.ai.flow.LoginCheck
import com.reciperepository.app.data.repo.MeasurementSystem
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.ThemeMode
import com.reciperepository.app.data.repo.maskKey
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.sync.SyncEngine
import com.reciperepository.app.ui.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Settings' state and actions. Choices save as they change and report through
 * one snackbar; typed forms submit from the card that holds them. Every save
 * mirrors one of the server's settings handlers.
 */
class SettingsViewModel(
    private val setup: AiSetup,
    private val settings: SettingsRepository,
    private val syncEngine: SyncEngine? = null,
) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    /** Typed keys and codes, deliberately unsaved, so process death forgets them. */
    val secrets = SecretInputs()

    /**
     * One save at a time. Each reads the current UI state, so the final stored
     * values equal the final UI state however fast the cook taps.
     */
    private val saves = Mutex()

    private var modelJob: Job? = null
    private var cleanerModelsJob: Job? = null
    private var signInJob: Job? = null

    init {
        loadAll()
        syncEngine?.let { engine ->
            viewModelScope.launch {
                engine.observeLinkState().collect { link ->
                    _state.update { it.copy(syncHub = link?.hub) }
                }
            }
        }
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
        if (provider == ai.provider) return
        _state.update {
            it.copy(ai = it.ai.copy(provider = provider, model = it.ai.modelFor(provider), modelOptions = emptyList()))
        }
        saveAi()
    }

    /** Records a typed model; the card's Save action commits it. */
    fun updateModel(model: String) {
        _state.update { it.copy(ai = it.ai.copy(model = model)) }
    }

    /** Saves the current model, for the endpoint fields' Done key and Save icon. */
    fun saveModel() {
        val ai = _state.value.ai
        val subscription = ai.provider == PROVIDER_CODEX || ai.provider == PROVIDER_CLAUDE
        if (!subscription && ai.model.isBlank()) return
        saveAi()
    }

    fun pickModel(model: String) {
        if (model == _state.value.ai.model) return
        _state.update { it.copy(ai = it.ai.copy(model = model)) }
        saveAi()
    }

    fun selectEffort(effort: ReasoningEffort) {
        if (effort == _state.value.ai.effort) return
        _state.update { it.copy(ai = it.ai.copy(effort = effort)) }
        saveAi()
    }

    private fun saveAi() = save(revert = ::revertAi) {
        val ai = _state.value.ai
        setup.saveAiSettings(ai.provider, ai.model, ai.effort)
        recordSavedModel(ai)
        loadModels(ai.provider)
        if (_state.value.cleaner.provider.isEmpty()) {
            val configured = setup.cleanerConfigured()
            _state.update { it.copy(cleaner = it.cleaner.copy(configured = configured)) }
        }
        SettingsNotice.SettingsSaved
    }

    /** Puts the AI card back on the stored values after a save was refused. */
    private suspend fun revertAi() {
        val snapshot = setup.snapshot()
        _state.update { it.copy(ai = snapshot.toCardState(newEndpoint = it.ai.newEndpoint)) }
        loadModels(_state.value.ai.provider)
    }

    /** Mirrors [AiSetup.saveAiSettings]: a blank model keeps the stored one. */
    private fun recordSavedModel(ai: AiCardState) {
        if (ai.model.isBlank()) return
        _state.update { current ->
            current.copy(
                ai = current.ai.copy(
                    codexModel = if (ai.provider == PROVIDER_CODEX) ai.model else current.ai.codexModel,
                    claudeModel = if (ai.provider == PROVIDER_CLAUDE) ai.model else current.ai.claudeModel,
                    endpoints = current.ai.endpoints.map { endpoint ->
                        if (endpoint.id == ai.provider) endpoint.copy(model = ai.model) else endpoint
                    },
                ),
            )
        }
    }

    fun checkLogin(provider: String) = save(revert = {}, busy = Busy.LoginCheck) {
        val notice = when (setup.checkLogin(provider)) {
            LoginCheck.Works -> loginWorksNotice(provider)
            LoginCheck.Refused -> SettingsNotice.LoginRefused
            LoginCheck.Failed -> SettingsNotice.LoginCheckFailed
        }
        refreshAi(selectSavedProvider = false)
        notice
    }

    fun updateNewEndpoint(transform: (NewEndpoint) -> NewEndpoint) {
        _state.update { current ->
            current.copy(ai = current.ai.copy(newEndpoint = transform(current.ai.newEndpoint)))
        }
    }

    fun addEndpoint() = save(revert = {}, busy = Busy.AddEndpoint) {
        val form = _state.value.ai.newEndpoint
        setup.addEndpoint(form.presetKey, form.baseUrl, secrets.endpointKey.text.toString(), form.model)
        secrets.endpointKey.clearText()
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = NewEndpoint())) }
        refreshAi(selectSavedProvider = true)
        SettingsNotice.ProviderAdded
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
            is SettingsConfirm.RemoveEndpoint -> save(revert = {}) {
                setup.deleteEndpoint(confirm.id)
                refreshAi(selectSavedProvider = true)
                SettingsNotice.ProviderRemoved
            }
            is SettingsConfirm.Disconnect -> save(revert = {}) {
                setup.disconnect(confirm.provider)
                refreshAi(selectSavedProvider = true)
                SettingsNotice.Disconnected
            }
        }
    }

    fun startCodexSignIn() {
        signInJob?.cancel()
        _state.update { it.copy(signIn = SignInState.Starting) }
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
        secrets.claudeCode.clearText()
        try {
            _state.update { it.copy(signIn = SignInState.Claude(setup.startClaude())) }
        } catch (e: Exception) {
            _state.update { it.copy(signIn = null) }
            fail(e)
        }
    }

    fun connectClaude() {
        if (_state.value.busy != null) return
        val signIn = (_state.value.signIn as? SignInState.Claude)?.signIn ?: return
        _state.update { current ->
            val claude = current.signIn as? SignInState.Claude ?: return@update current
            current.copy(signIn = claude.copy(error = null, errorText = null))
        }
        save(revert = {}, busy = Busy.ClaudeExchange) {
            when (val result = setup.exchangeClaude(signIn, secrets.claudeCode.text.toString())) {
                ClaudeExchange.Complete -> {
                    secrets.claudeCode.clearText()
                    _state.update { it.copy(signIn = null) }
                    // A first connection also selects Claude; reconnecting leaves the choice alone.
                    val first = !_state.value.ai.claude.configured
                    if (first) setup.saveAiSettings(PROVIDER_CLAUDE, "", _state.value.ai.effort)
                    refreshAi(selectSavedProvider = first)
                    SettingsNotice.ClaudeConnected
                }
                ClaudeExchange.MissingCode -> {
                    failClaude(SignInError.ClaudeCodeMissing)
                    null
                }
                ClaudeExchange.Expired -> {
                    failClaude(SignInError.ClaudeExpired)
                    null
                }
                is ClaudeExchange.Failed -> {
                    failClaude(text = result.message)
                    null
                }
            }
        }
    }

    fun dismissSignIn() {
        signInJob?.cancel()
        signInJob = null
        secrets.claudeCode.clearText()
        _state.update { it.copy(signIn = null) }
    }

    fun selectCleanerProvider(provider: String) {
        if (provider == _state.value.cleaner.provider) return
        _state.update {
            it.copy(cleaner = it.cleaner.copy(provider = provider, model = "", modelOptions = emptyList()))
        }
        save(revert = ::refreshCleaner) {
            val cleaner = _state.value.cleaner
            setup.saveCleaner(cleaner.provider, cleaner.model)
            refreshCleaner()
            SettingsNotice.CleanerSaved
        }
    }

    fun updateCleanerModel(model: String) {
        _state.update { it.copy(cleaner = it.cleaner.copy(model = model)) }
    }

    fun saveCleanerModel(model: String) = save(revert = ::refreshCleaner) {
        setup.saveCleaner(_state.value.cleaner.provider, model)
        refreshCleaner()
        SettingsNotice.CleanerSaved
    }

    private fun loadCleanerModels() {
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

    fun saveWebSearchKey() = save(revert = {}, busy = Busy.SearchKey) {
        val provider = _state.value.webSearch.provider
        val key = secrets.webSearchKey.text.toString()
        setup.addWebSearchKey(provider, key)
        secrets.webSearchKey.clearText()
        _state.update {
            it.copy(
                webSearch = it.webSearch.copy(
                    savedProvider = provider,
                    savedKeyMasked = maskKey(key.trimUnicode()),
                ),
            )
        }
        SettingsNotice.SearchKeySaved
    }

    fun removeWebSearchKey() = save(revert = {}, busy = Busy.SearchKey) {
        setup.removeWebSearchKey()
        _state.update {
            it.copy(webSearch = it.webSearch.copy(savedProvider = "", savedKeyMasked = ""))
        }
        SettingsNotice.SearchKeyRemoved
    }

    fun selectMeasurement(system: MeasurementSystem) {
        if (system == _state.value.units) return
        _state.update { it.copy(units = system) }
        save(revert = { _state.update { it.copy(units = settings.measurementSystem()) } }) {
            settings.setMeasurementSystem(_state.value.units)
            SettingsNotice.UnitsSaved
        }
    }

    fun setChatEnabled(enabled: Boolean) {
        if (enabled == _state.value.chatEnabled) return
        _state.update { it.copy(chatEnabled = enabled) }
        save(revert = { _state.update { it.copy(chatEnabled = settings.recipeChatEnabled()) } }) {
            settings.setRecipeChatEnabled(_state.value.chatEnabled)
            SettingsNotice.ChatSaved
        }
    }

    fun selectTheme(mode: ThemeMode) {
        if (mode == _state.value.display.themeMode) return
        _state.update { it.copy(display = it.display.copy(themeMode = mode)) }
        saveDisplay()
    }

    fun setDynamicColour(enabled: Boolean) {
        if (enabled == _state.value.display.dynamicColour) return
        _state.update { it.copy(display = it.display.copy(dynamicColour = enabled)) }
        saveDisplay()
    }

    private fun saveDisplay() = save(revert = ::reloadDisplay) {
        settings.setDisplaySettings(_state.value.display)
        SettingsNotice.DisplaySaved
    }

    private suspend fun reloadDisplay() {
        val display = settings.displaySettings()
        _state.update { it.copy(display = display) }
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
                loadCleanerModels()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, loadError = e.userMessage()) }
            }
        }
    }

    /** Refreshes the AI card after a login or endpoint change, keeping the form in place. */
    private suspend fun refreshAi(selectSavedProvider: Boolean) {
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
            )
        }
        loadModels(_state.value.ai.provider)
        if (cleanerSourceChanged) loadCleanerModels()
    }

    /** Re-reads the saved cleaner setup, without a result to show. */
    private suspend fun refreshCleaner() {
        val snapshot = setup.snapshot()
        _state.update {
            it.copy(
                cleaner = CleanerCardState(
                    provider = snapshot.cleanerProvider,
                    model = snapshot.cleanerModel,
                    configured = snapshot.cleanerConfigured,
                ),
            )
        }
        loadCleanerModels()
    }

    private fun AiSetupSnapshot.toCardState(newEndpoint: NewEndpoint = NewEndpoint()): AiCardState {
        val card = AiCardState(
            provider = provider,
            effort = effort,
            codex = codex,
            claude = claude,
            codexModel = codexModel,
            claudeModel = claudeModel,
            endpoints = endpoints,
            newEndpoint = newEndpoint,
        )
        return card.copy(model = card.modelFor(provider))
    }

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
                    refreshAi(selectSavedProvider = false)
                    showNotice(SettingsNotice.CodexConnected)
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

    /**
     * Runs one save or submit under [saves], then shows its notice; a null
     * notice means the block reported inside its own dialog. [NonCancellable]
     * lets a tap followed by Back still land; a write takes milliseconds.
     */
    private fun save(
        revert: suspend () -> Unit,
        busy: Busy? = null,
        block: suspend () -> SettingsNotice?,
    ) {
        if (busy != null) {
            if (_state.value.busy != null) return
            _state.update { it.copy(busy = busy) }
        }
        viewModelScope.launch {
            try {
                val notice = withContext(NonCancellable) { saves.withLock { block() } }
                if (notice != null) showNotice(notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                revert()
                fail(e)
            } finally {
                if (busy != null) _state.update { it.copy(busy = null) }
            }
        }
    }

    private fun showNotice(notice: SettingsNotice) {
        _state.update {
            if (it.message is SettingsMessage.Failed) it else it.copy(message = SettingsMessage.Notice(notice))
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
