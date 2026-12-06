package com.reciperepository.app.data.repo

import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.domain.stamp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** The units generated recipes are written in. */
enum class MeasurementSystem(val db: String) {
    Metric("metric"),
    Imperial("imperial"),
    Source("source"),
}

/** The reasoning efforts the AI protocol offers. */
enum class ReasoningEffort(val db: String) {
    Low("low"),
    Medium("medium"),
    High("high"),
    XHigh("xhigh"),
    Max("max"),
}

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
 * - `reasoning_effort` — [ReasoningEffort], default low.
 * - `media_cleaner_provider` / `media_cleaner_model` — blank means follow the
 *   active provider / its model.
 * - `measurement_system` — [MeasurementSystem], absent or unknown is source.
 * - `step_moments` — video step moments, on unless "off".
 * - `recipe_chat` — the Ask drawer, on unless "off".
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
        val id = provider.trim()
        if (id.isEmpty()) throw DataError.Invalid("Choose an AI provider.")
        set(KEY_AI_PROVIDER, id)
    }

    suspend fun codexModel(): String = value(KEY_MODEL) ?: DEFAULT_CODEX_MODEL

    suspend fun setCodexModel(model: String) {
        set(KEY_MODEL, model.trim())
    }

    suspend fun claudeModel(): String = value(KEY_CLAUDE_MODEL) ?: DEFAULT_CLAUDE_MODEL

    suspend fun setClaudeModel(model: String) {
        set(KEY_CLAUDE_MODEL, model.trim())
    }

    suspend fun reasoningEffort(): ReasoningEffort {
        val stored = value(KEY_REASONING_EFFORT)
        return ReasoningEffort.entries.firstOrNull { it.db == stored } ?: ReasoningEffort.Low
    }

    suspend fun setReasoningEffort(effort: ReasoningEffort) {
        set(KEY_REASONING_EFFORT, effort.db)
    }

    /** The video cleaner's own provider; null follows the active AI provider. */
    suspend fun mediaCleanerProvider(): String? = nonBlank(KEY_MEDIA_CLEANER_PROVIDER)

    suspend fun setMediaCleanerProvider(provider: String) {
        set(KEY_MEDIA_CLEANER_PROVIDER, provider.trim())
    }

    /** The video cleaner's own model; null uses its provider's model. */
    suspend fun mediaCleanerModel(): String? = nonBlank(KEY_MEDIA_CLEANER_MODEL)

    suspend fun setMediaCleanerModel(model: String) {
        set(KEY_MEDIA_CLEANER_MODEL, model.trim())
    }

    suspend fun measurementSystem(): MeasurementSystem {
        val stored = value(KEY_MEASUREMENT_SYSTEM)
        return MeasurementSystem.entries.firstOrNull { it.db == stored } ?: MeasurementSystem.Source
    }

    suspend fun setMeasurementSystem(system: MeasurementSystem) {
        set(KEY_MEASUREMENT_SYSTEM, system.db)
    }

    suspend fun stepMomentsEnabled(): Boolean = value(KEY_STEP_MOMENTS) != OFF

    suspend fun setStepMomentsEnabled(enabled: Boolean) {
        set(KEY_STEP_MOMENTS, if (enabled) ON else OFF)
    }

    suspend fun recipeChatEnabled(): Boolean = value(KEY_RECIPE_CHAT) != OFF

    suspend fun setRecipeChatEnabled(enabled: Boolean) {
        set(KEY_RECIPE_CHAT, if (enabled) ON else OFF)
    }

    private suspend fun nonBlank(key: String): String? =
        value(key)?.takeIf { it.isNotBlank() }

    private companion object {
        const val KEY_AI_PROVIDER = "ai_provider"
        const val KEY_MODEL = "model"
        const val KEY_CLAUDE_MODEL = "claude_model"
        const val KEY_REASONING_EFFORT = "reasoning_effort"
        const val KEY_MEDIA_CLEANER_PROVIDER = "media_cleaner_provider"
        const val KEY_MEDIA_CLEANER_MODEL = "media_cleaner_model"
        const val KEY_MEASUREMENT_SYSTEM = "measurement_system"
        const val KEY_STEP_MOMENTS = "step_moments"
        const val KEY_RECIPE_CHAT = "recipe_chat"
        const val ON = "on"
        const val OFF = "off"
    }
}
