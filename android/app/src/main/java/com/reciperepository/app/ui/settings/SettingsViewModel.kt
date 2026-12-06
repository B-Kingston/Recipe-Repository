package com.reciperepository.app.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.R
import com.reciperepository.app.ai.PROVIDER_CLAUDE
import com.reciperepository.app.ai.PROVIDER_CODEX
import com.reciperepository.app.ai.ProviderPresets
import com.reciperepository.app.ai.flow.AiSetup
import com.reciperepository.app.ai.flow.AiSetupSnapshot
import com.reciperepository.app.ai.flow.ClaudeExchange
import com.reciperepository.app.ai.flow.ClaudeSignIn
import com.reciperepository.app.ai.flow.CodexPoll
import com.reciperepository.app.ai.flow.CodexSignIn
import com.reciperepository.app.ai.flow.EndpointSetup
import com.reciperepository.app.ai.flow.LoginCheck
import com.reciperepository.app.ai.flow.ProviderHealth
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

/** The Settings cards, so a save's notice can appear in the card that saved. */
enum class SettingsCard { Ai, Cleaner, WebSearch, Units, Chat, Display }

/** Confirmation a destructive button asks for first. */
sealed interface SettingsConfirm {
    data class RemoveEndpoint(val id: String, val name: String) : SettingsConfirm

    data class Disconnect(val provider: String) : SettingsConfirm
}

/**
 * One card's in-place result: a fixed notice from the screen's copy, or a
 * failure that already carries the server's wording.
 */
sealed interface SettingsMessage {
    val card: SettingsCard
    val isError: Boolean

    data class Notice(
        override val card: SettingsCard,
        @StringRes val textRes: Int,
        override val isError: Boolean = false,
    ) : SettingsMessage

    data class Failed(override val card: SettingsCard, val text: String) : SettingsMessage {
        override val isError: Boolean get() = true
    }
}

/** A subscription sign-in being shown, as a dialog over Settings. */
sealed interface SignInState {
    data class Starting(val provider: String) : SignInState

    data class Codex(
        val userCode: String,
        val verificationUrl: String,
        @StringRes val errorRes: Int? = null,
        val errorText: String? = null,
    ) : SignInState

    data class Claude(
        val signIn: ClaudeSignIn,
        val code: String = "",
        @StringRes val errorRes: Int? = null,
        val errorText: String? = null,
    ) : SignInState
}

/** The "Add a provider with an API key" form. */
data class NewEndpoint(
    val presetKey: String = ProviderPresets.all.first().key,
    val baseUrl: String = "",
    val model: String = "",
    val apiKey: String = "",
)

/** The AI provider card: the draft choice, the saved statuses, and the add form. */
data class AiCardState(
    /** The selection being edited; only Save makes it the generation provider. */
    val provider: String = PROVIDER_CODEX,
    val model: String = "",
    val modelOptions: List<String> = emptyList(),
    val effort: ReasoningEffort = ReasoningEffort.Low,
    val activeProvider: String = PROVIDER_CODEX,
    val codex: ProviderHealth = ProviderHealth(configured = false, refused = false),
    val claude: ProviderHealth = ProviderHealth(configured = false, refused = false),
    val codexModel: String = "",
    val claudeModel: String = "",
    val endpoints: List<EndpointSetup> = emptyList(),
    val activeRefused: Boolean = false,
    val newEndpoint: NewEndpoint = NewEndpoint(),
)

/** The saved model each provider generates with. */
fun AiCardState.modelFor(provider: String): String = when (provider) {
    PROVIDER_CODEX -> codexModel
    PROVIDER_CLAUDE -> claudeModel
    else -> endpoints.firstOrNull { it.id == provider }?.model.orEmpty()
}

/** The model a fresh snapshot says [provider] generates with. */
fun AiSetupSnapshot.modelFor(provider: String): String = when (provider) {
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
    val key: String = "",
)

data class UnitsCardState(
    val selected: MeasurementSystem = MeasurementSystem.Source,
    val saved: MeasurementSystem = MeasurementSystem.Source,
)

data class ChatCardState(val enabled: Boolean = true, val saved: Boolean = true)

data class DisplayCardState(
    val theme: ThemeMode = ThemeMode.System,
    val savedTheme: ThemeMode = ThemeMode.System,
    val dynamicColour: Boolean = true,
)

data class SettingsUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val ai: AiCardState = AiCardState(),
    val cleaner: CleanerCardState = CleanerCardState(),
    val webSearch: WebSearchCardState = WebSearchCardState(),
    val units: UnitsCardState = UnitsCardState(),
    val chat: ChatCardState = ChatCardState(),
    val display: DisplayCardState = DisplayCardState(),
    val message: SettingsMessage? = null,
    val confirm: SettingsConfirm? = null,
    val signIn: SignInState? = null,
)

/**
 * Settings' state and actions. Every save mirrors one of the server's
 * settings handlers and confirms in the card that saved, with its notice.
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
        loadAll(resetAi = true)
    }

    fun retry() {
        _state.update { it.copy(loading = true, loadError = null) }
        loadAll(resetAi = true)
    }

    fun selectProvider(provider: String) {
        _state.update {
            it.copy(ai = it.ai.copy(provider = provider, model = it.ai.modelFor(provider)))
        }
        loadModels(provider)
    }

    fun selectModel(model: String) {
        _state.update { it.copy(ai = it.ai.copy(model = model)) }
    }

    fun selectEffort(effort: ReasoningEffort) {
        _state.update { it.copy(ai = it.ai.copy(effort = effort)) }
    }

    fun saveAi() = launchAction(SettingsCard.Ai) {
        val ai = _state.value.ai
        setup.saveAiSettings(ai.provider, ai.model, ai.effort)
        loadAll(SettingsMessage.Notice(SettingsCard.Ai, R.string.notice_settings_saved))
    }

    fun checkLogin(provider: String) = launchAction(SettingsCard.Ai) {
        val message = when (setup.checkLogin(provider)) {
            LoginCheck.Works -> SettingsMessage.Notice(SettingsCard.Ai, loginWorksNotice(provider))
            LoginCheck.Refused -> SettingsMessage.Notice(
                SettingsCard.Ai,
                R.string.settings_error_login_refused,
                isError = true,
            )
            LoginCheck.Failed -> SettingsMessage.Notice(
                SettingsCard.Ai,
                R.string.settings_error_login_check_failed,
                isError = true,
            )
        }
        reloadAi(message)
    }

    fun updateNewEndpointPreset(presetKey: String) {
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = it.ai.newEndpoint.copy(presetKey = presetKey))) }
    }

    fun updateNewEndpointBaseUrl(value: String) {
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = it.ai.newEndpoint.copy(baseUrl = value))) }
    }

    fun updateNewEndpointModel(value: String) {
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = it.ai.newEndpoint.copy(model = value))) }
    }

    fun updateNewEndpointKey(value: String) {
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = it.ai.newEndpoint.copy(apiKey = value))) }
    }

    fun addEndpoint() = launchAction(SettingsCard.Ai) {
        val form = _state.value.ai.newEndpoint
        setup.addEndpoint(form.presetKey, form.baseUrl, form.apiKey, form.model)
        _state.update { it.copy(ai = it.ai.copy(newEndpoint = NewEndpoint())) }
        loadAll(SettingsMessage.Notice(SettingsCard.Ai, R.string.notice_provider_added), resetAi = true)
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
            is SettingsConfirm.RemoveEndpoint -> removeEndpoint(confirm.id)
            is SettingsConfirm.Disconnect -> disconnect(confirm.provider)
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
                fail(SettingsCard.Ai, e)
            }
        }
    }

    fun startClaudeSignIn() {
        signInJob?.cancel()
        try {
            _state.update {
                it.copy(signIn = SignInState.Claude(setup.startClaude()))
            }
        } catch (e: Exception) {
            _state.update { it.copy(signIn = null) }
            fail(SettingsCard.Ai, e)
        }
    }

    fun updateClaudeCode(code: String) {
        _state.update { current ->
            val claude = current.signIn as? SignInState.Claude ?: return@update current
            current.copy(signIn = claude.copy(code = code, errorRes = null, errorText = null))
        }
    }

    fun connectClaude() {
        val claude = _state.value.signIn as? SignInState.Claude ?: return
        launchAction(SettingsCard.Ai) {
            when (val result = setup.exchangeClaude(claude.signIn, claude.code)) {
                ClaudeExchange.Complete -> {
                    _state.update { it.copy(signIn = null) }
                    reloadAi(SettingsMessage.Notice(SettingsCard.Ai, R.string.notice_claude_connected))
                }
                ClaudeExchange.MissingCode -> failClaude(R.string.settings_error_claude_code_missing)
                ClaudeExchange.Expired -> failClaude(R.string.settings_error_claude_expired)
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
        _state.update {
            it.copy(cleaner = it.cleaner.copy(provider = provider, model = "", modelOptions = emptyList()))
        }
        loadCleanerModels()
    }

    fun updateCleanerModel(model: String) {
        _state.update { it.copy(cleaner = it.cleaner.copy(model = model)) }
    }

    fun loadCleanerModels() {
        val source = _state.value.cleaner.provider.ifEmpty { _state.value.ai.activeProvider }
        cleanerModelsJob?.cancel()
        cleanerModelsJob = viewModelScope.launch {
            val options = modelsOrEmpty(source)
            _state.update { current ->
                val stillSource = current.cleaner.provider.ifEmpty { current.ai.activeProvider } == source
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

    fun saveCleaner() = launchAction(SettingsCard.Cleaner) {
        val cleaner = _state.value.cleaner
        setup.saveCleaner(cleaner.provider, cleaner.model)
        loadAll(SettingsMessage.Notice(SettingsCard.Cleaner, R.string.notice_cleaner_saved))
    }

    fun selectWebSearchProvider(provider: String) {
        _state.update { it.copy(webSearch = it.webSearch.copy(provider = provider)) }
    }

    fun updateWebSearchKey(key: String) {
        _state.update { it.copy(webSearch = it.webSearch.copy(key = key)) }
    }

    fun saveWebSearchKey() = launchAction(SettingsCard.WebSearch) {
        val web = _state.value.webSearch
        setup.addWebSearchKey(web.provider, web.key)
        _state.update {
            it.copy(
                webSearch = it.webSearch.copy(
                    savedProvider = web.provider,
                    savedKeyMasked = maskKey(web.key.trimUnicode()),
                    key = "",
                ),
                message = SettingsMessage.Notice(SettingsCard.WebSearch, R.string.notice_web_search_saved),
            )
        }
    }

    fun removeWebSearchKey() = launchAction(SettingsCard.WebSearch) {
        setup.removeWebSearchKey()
        _state.update {
            it.copy(
                webSearch = it.webSearch.copy(savedProvider = "", savedKeyMasked = "", key = ""),
                message = SettingsMessage.Notice(SettingsCard.WebSearch, R.string.notice_web_search_removed),
            )
        }
    }

    fun selectMeasurement(system: MeasurementSystem) {
        _state.update { it.copy(units = it.units.copy(selected = system)) }
    }

    fun saveUnits() = launchAction(SettingsCard.Units) {
        val system = _state.value.units.selected
        settings.setMeasurementSystem(system)
        _state.update {
            it.copy(
                units = UnitsCardState(selected = system, saved = system),
                message = SettingsMessage.Notice(SettingsCard.Units, R.string.notice_units_saved),
            )
        }
    }

    fun setChatEnabled(enabled: Boolean) {
        _state.update { it.copy(chat = it.chat.copy(enabled = enabled)) }
    }

    fun saveChat() = launchAction(SettingsCard.Chat) {
        val enabled = _state.value.chat.enabled
        settings.setRecipeChatEnabled(enabled)
        _state.update {
            it.copy(
                chat = ChatCardState(enabled = enabled, saved = enabled),
                message = SettingsMessage.Notice(SettingsCard.Chat, R.string.notice_chat_saved),
            )
        }
    }

    fun selectTheme(mode: ThemeMode) {
        _state.update { it.copy(display = it.display.copy(theme = mode)) }
    }

    fun setDynamicColour(enabled: Boolean) {
        _state.update { it.copy(display = it.display.copy(dynamicColour = enabled)) }
    }

    fun saveDisplay() = launchAction(SettingsCard.Display) {
        val draft = _state.value.display
        settings.setDisplaySettings(DisplaySettings(draft.theme, draft.dynamicColour))
        _state.update {
            it.copy(
                display = DisplayCardState(
                    theme = draft.theme,
                    savedTheme = draft.theme,
                    dynamicColour = draft.dynamicColour,
                ),
                message = SettingsMessage.Notice(SettingsCard.Display, R.string.notice_display_saved),
            )
        }
    }

    private fun removeEndpoint(id: String) = launchAction(SettingsCard.Ai) {
        setup.deleteEndpoint(id)
        loadAll(SettingsMessage.Notice(SettingsCard.Ai, R.string.notice_provider_removed), resetAi = true)
    }

    private fun disconnect(provider: String) = launchAction(SettingsCard.Ai) {
        setup.disconnect(provider)
        loadAll(SettingsMessage.Notice(SettingsCard.Ai, R.string.notice_disconnected), resetAi = true)
    }

    private fun loadAll(message: SettingsMessage? = null, resetAi: Boolean = false) {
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
                        ai = AiCardState(
                            provider = if (resetAi) snapshot.provider else it.ai.provider,
                            model = if (resetAi) {
                                snapshot.modelFor(snapshot.provider)
                            } else {
                                it.ai.model
                            },
                            effort = if (resetAi) snapshot.effort else it.ai.effort,
                            modelOptions = if (resetAi) emptyList() else it.ai.modelOptions,
                            activeProvider = snapshot.provider,
                            codex = snapshot.codex,
                            claude = snapshot.claude,
                            codexModel = snapshot.codexModel,
                            claudeModel = snapshot.claudeModel,
                            endpoints = snapshot.endpoints,
                            activeRefused = snapshot.activeRefused,
                            newEndpoint = it.ai.newEndpoint,
                        ),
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
                        units = UnitsCardState(selected = units, saved = units),
                        chat = ChatCardState(enabled = chat, saved = chat),
                        display = DisplayCardState(
                            theme = display.themeMode,
                            savedTheme = display.themeMode,
                            dynamicColour = display.dynamicColour,
                        ),
                        message = message,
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

    /** Refreshes the providers' health and the endpoints without discarding the draft choice. */
    private suspend fun reloadAi(message: SettingsMessage) {
        val snapshot = setup.snapshot()
        _state.update {
            it.copy(
                ai = it.ai.copy(
                    activeProvider = snapshot.provider,
                    codex = snapshot.codex,
                    claude = snapshot.claude,
                    codexModel = snapshot.codexModel,
                    claudeModel = snapshot.claudeModel,
                    endpoints = snapshot.endpoints,
                    activeRefused = snapshot.activeRefused,
                ),
                message = message,
                confirm = null,
            )
        }
        loadModels(_state.value.ai.provider)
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
                    reloadAi(SettingsMessage.Notice(SettingsCard.Ai, R.string.notice_codex_connected))
                    return
                }
                CodexPoll.Expired -> {
                    failCodex(R.string.settings_error_codex_expired)
                    return
                }
                CodexPoll.Unreachable -> {
                    unreachable += 1
                    if (unreachable >= CODEX_POLL_FAILURES) {
                        failCodex(R.string.settings_error_codex_check_failed)
                        return
                    }
                }
                is CodexPoll.Failed -> {
                    if (result.message.isBlank()) {
                        failCodex(R.string.settings_error_codex_failed)
                    } else {
                        failCodex(text = result.message)
                    }
                    return
                }
            }
        }
    }

    private fun failCodex(@StringRes errorRes: Int? = null, text: String? = null) {
        _state.update { current ->
            val codex = current.signIn as? SignInState.Codex ?: return@update current
            current.copy(signIn = codex.copy(errorRes = errorRes, errorText = text))
        }
    }

    private fun failClaude(@StringRes errorRes: Int? = null, text: String? = null) {
        _state.update { current ->
            val claude = current.signIn as? SignInState.Claude ?: return@update current
            current.copy(signIn = claude.copy(errorRes = errorRes, errorText = text))
        }
    }

    private fun launchAction(card: SettingsCard, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(card, e)
            }
        }
    }

    private fun fail(card: SettingsCard, error: Throwable) {
        _state.update { it.copy(message = SettingsMessage.Failed(card, error.userMessage())) }
    }

    private fun loginWorksNotice(provider: String): Int = when (provider) {
        PROVIDER_CODEX -> R.string.notice_codex_login_works
        PROVIDER_CLAUDE -> R.string.notice_claude_login_works
        else -> R.string.notice_endpoint_key_works
    }

    private companion object {
        /** The server's page gives up after four failed status checks. */
        const val CODEX_POLL_FAILURES = 4
    }
}

/** The discovered list with the saved model kept first when discovery lost it. */
private fun withCurrent(values: List<String>, current: String): List<String> =
    if (current.isNotBlank() && current !in values) listOf(current) + values else values
