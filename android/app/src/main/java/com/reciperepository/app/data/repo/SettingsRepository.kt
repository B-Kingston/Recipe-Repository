package com.reciperepository.app.data.repo

import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.domain.ReasoningEffort
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** The units generated recipes are written in. */
enum class MeasurementSystem(val db: String) {
    Metric("metric"),
    Imperial("imperial"),
    Source("source"),
}

/** Whether the app follows the system's light/dark setting or overrides it. */
enum class ThemeMode(val db: String) {
    System("system"),
    Light("light"),
    Dark("dark"),
}

/** The Display settings, read together so the theme applies both at once. */
data class DisplaySettings(
    val themeMode: ThemeMode = ThemeMode.System,
    /** On only when the cook turns it on; Enamelware is the default look. */
    val dynamicColour: Boolean = false,
)

/** Provider ids that are not an ai_endpoints row. */
const val AI_PROVIDER_CODEX: String = "pi"
const val AI_PROVIDER_CLAUDE: String = "claude"

/** Fallbacks when the cook has not chosen a model. */
const val DEFAULT_CODEX_MODEL: String = "gpt-6-luna"
const val DEFAULT_CLAUDE_MODEL: String = "claude-sonnet-5-5"

/**
 * Typed access to app_settings. Keys ported from src/settings.rs and
 * src/main.rs:
 * - `ai_provider` — "pi" (Codex), "claude", or an ai_endpoints id; absent is "pi".
 * - `model` — the Codex model, default [DEFAULT_CODEX_MODEL].
 * - `claude_model` — the Claude subscription model, default [DEFAULT_CLAUDE_MODEL].
 * - `reasoning_effort` — domain [ReasoningEffort], default low.
 * - `media_cleaner_provider` / `media_cleaner_model` — blank means follow the
 *   active provider / its model.
 * - `measurement_system` — [MeasurementSystem], absent or unknown is source.
 * - `recipe_chat` — the Ask drawer, on unless "off".
 * - `display_theme` / `display_dynamic_colour` — [DisplaySettings], absent is
 *   the system theme with dynamic colour off.
 * - `ai_onboarding_done` — "on" once the guided AI setup was finished, skipped,
 *   or found unnecessary because a provider is already connected.
 * - `ai_onboarding_choice` — the non-secret provider choice the guide resumes
 *   with (e.g. "pi", "claude", "api:openai"), absent when there is none. Secrets
 *   never live here; only [com.reciperepository.app.ai.flow.AiSetup] and
 *   SecretStore hold them.
 *
 * `ai_source` (group AI logins) and `search_engine` (the embedding sidecar) are
 * dropped with groups and embeddings; the library view and drawer-open keys
 * remain available through [value]/[set] for their screens.
 */
class SettingsRepository(private val db: AppDatabase) {

    private val settings = db.settingsDao()

    suspend fun value(key: String): String? = settings.value(key)

    fun observe(key: String): Flow<String?> = settings.observe(key).map { it?.value }

    suspend fun set(key: String, value: String) {
        settings.set(key, value, stamp())
    }

    suspend fun remove(key: String) {
        settings.remove(key)
    }

    suspend fun aiProvider(): String = value(KEY_AI_PROVIDER) ?: AI_PROVIDER_CODEX

    suspend fun setAiProvider(provider: String) {
        val id = provider.trimUnicode()
        if (id.isEmpty()) throw DataError.Invalid("Choose an AI provider.")
        set(KEY_AI_PROVIDER, id)
    }

    suspend fun codexModel(): String = value(KEY_MODEL) ?: DEFAULT_CODEX_MODEL

    suspend fun setCodexModel(model: String) {
        set(KEY_MODEL, model.trimUnicode())
    }

    suspend fun claudeModel(): String = value(KEY_CLAUDE_MODEL) ?: DEFAULT_CLAUDE_MODEL

    suspend fun setClaudeModel(model: String) {
        set(KEY_CLAUDE_MODEL, model.trimUnicode())
    }

    suspend fun reasoningEffort(): ReasoningEffort =
        ReasoningEffort.fromWire(value(KEY_REASONING_EFFORT)) ?: ReasoningEffort.Low

    suspend fun setReasoningEffort(effort: ReasoningEffort) {
        set(KEY_REASONING_EFFORT, effort.wire)
    }

    /** The video cleaner's own provider; null follows the active AI provider. */
    suspend fun mediaCleanerProvider(): String? = nonBlank(KEY_MEDIA_CLEANER_PROVIDER)

    suspend fun setMediaCleanerProvider(provider: String) {
        set(KEY_MEDIA_CLEANER_PROVIDER, provider.trimUnicode())
    }

    /** The video cleaner's own model; null uses its provider's model. */
    suspend fun mediaCleanerModel(): String? = nonBlank(KEY_MEDIA_CLEANER_MODEL)

    suspend fun setMediaCleanerModel(model: String) {
        set(KEY_MEDIA_CLEANER_MODEL, model.trimUnicode())
    }

    suspend fun measurementSystem(): MeasurementSystem {
        val stored = value(KEY_MEASUREMENT_SYSTEM)
        return MeasurementSystem.entries.firstOrNull { it.db == stored } ?: MeasurementSystem.Source
    }

    suspend fun setMeasurementSystem(system: MeasurementSystem) {
        set(KEY_MEASUREMENT_SYSTEM, system.db)
    }

    suspend fun recipeChatEnabled(): Boolean = value(KEY_RECIPE_CHAT) != OFF

    suspend fun setRecipeChatEnabled(enabled: Boolean) {
        set(KEY_RECIPE_CHAT, if (enabled) ON else OFF)
    }

    suspend fun displaySettings(): DisplaySettings = DisplaySettings(
        themeMode = themeMode(value(KEY_DISPLAY_THEME)),
        dynamicColour = value(KEY_DISPLAY_DYNAMIC_COLOUR) == ON,
    )

    /** The live Display settings, so MainActivity can restyle the whole app as they are saved. */
    fun observeDisplaySettings(): Flow<DisplaySettings> =
        combine(observe(KEY_DISPLAY_THEME), observe(KEY_DISPLAY_DYNAMIC_COLOUR)) { theme, colour ->
            DisplaySettings(themeMode(theme), colour == ON)
        }

    suspend fun setDisplaySettings(display: DisplaySettings) {
        set(KEY_DISPLAY_THEME, display.themeMode.db)
        set(KEY_DISPLAY_DYNAMIC_COLOUR, if (display.dynamicColour) ON else OFF)
    }

    /** Whether the guided AI setup was dismissed or completed (or skipped for an existing provider). */
    suspend fun aiOnboardingDone(): Boolean = value(KEY_AI_ONBOARDING_DONE) == ON

    suspend fun setAiOnboardingDone(done: Boolean) {
        set(KEY_AI_ONBOARDING_DONE, if (done) ON else OFF)
    }

    /** The non-secret provider choice a paused AI setup resumes with; already validated by its parser. */
    suspend fun aiOnboardingChoice(): String? = nonBlank(KEY_AI_ONBOARDING_CHOICE)

    suspend fun setAiOnboardingChoice(choice: String) {
        val stored = choice.trimUnicode()
        if (stored.isEmpty()) throw DataError.Invalid("Choose a provider.")
        set(KEY_AI_ONBOARDING_CHOICE, stored)
    }

    suspend fun clearAiOnboardingChoice() {
        remove(KEY_AI_ONBOARDING_CHOICE)
    }

    private suspend fun nonBlank(key: String): String? =
        value(key)?.takeIf { it.isNotBlank() }

    private fun themeMode(stored: String?): ThemeMode =
        ThemeMode.entries.firstOrNull { it.db == stored } ?: ThemeMode.System

    private companion object {
        const val KEY_AI_PROVIDER = "ai_provider"
        const val KEY_MODEL = "model"
        const val KEY_CLAUDE_MODEL = "claude_model"
        const val KEY_REASONING_EFFORT = "reasoning_effort"
        const val KEY_MEDIA_CLEANER_PROVIDER = "media_cleaner_provider"
        const val KEY_MEDIA_CLEANER_MODEL = "media_cleaner_model"
        const val KEY_MEASUREMENT_SYSTEM = "measurement_system"
        const val KEY_RECIPE_CHAT = "recipe_chat"
        const val KEY_DISPLAY_THEME = "display_theme"
        const val KEY_DISPLAY_DYNAMIC_COLOUR = "display_dynamic_colour"
        const val KEY_AI_ONBOARDING_DONE = "ai_onboarding_done"
        const val KEY_AI_ONBOARDING_CHOICE = "ai_onboarding_choice"
        const val ON = "on"
        const val OFF = "off"
    }
}
