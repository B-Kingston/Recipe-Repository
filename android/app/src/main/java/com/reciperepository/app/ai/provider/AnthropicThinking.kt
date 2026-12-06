package com.reciperepository.app.ai.provider

import com.reciperepository.app.domain.ReasoningEffort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The thinking fields of a Messages API request. */
internal data class AnthropicThinking(
    val maxTokens: Int,
    val thinking: JsonObject,
    val outputConfig: JsonObject? = null,
)

private val CLAUDE_MODEL = Regex("""claude-[a-z]+-(\d+)(?:-(\d)(?=$|[-@.:]))?""")
private val CLAUDE_VERSION_FIRST = Regex("""claude-(\d+)(?:-(\d))?-[a-z]""")

/** A Claude generation as { major, minor }, or null for an unrecognised id. */
internal data class ClaudeGeneration(val major: Int, val minor: Int)

/**
 * Reads both "claude-sonnet-5-5" / "claude-opus-4-5-20251101" and the older
 * "claude-3-7-sonnet-20250219" order, with or without a platform prefix.
 */
internal fun claudeGeneration(modelId: String?): ClaudeGeneration? {
    val id = modelId.orEmpty().lowercase()
    val match = CLAUDE_MODEL.find(id) ?: CLAUDE_VERSION_FIRST.find(id) ?: return null
    val major = match.groupValues[1].toIntOrNull() ?: return null
    val minor = match.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
    return ClaudeGeneration(major, minor)
}

/**
 * Claude 4.6 and later use adaptive thinking steered by
 * output_config.effort; manual budget_tokens is rejected from Opus 4.7 on.
 * Earlier models keep effort-scaled budgets. An unrecognised id is treated as
 * current, and the 4.6 models run xhigh as max because they lack xhigh.
 */
internal fun anthropicThinking(modelId: String?, effort: ReasoningEffort): AnthropicThinking {
    val generation = claudeGeneration(modelId)
    val adaptive = generation == null || generation.major > 4 || generation.major == 4 && generation.minor >= 6
    if (adaptive) {
        val noXhigh = generation?.major == 4 && generation.minor == 6
        return AnthropicThinking(
            maxTokens = ANTHROPIC_ADAPTIVE_MAX_TOKENS,
            thinking = buildJsonObject { put("type", "adaptive") },
            outputConfig = buildJsonObject {
                put("effort", if (effort == ReasoningEffort.XHigh && noXhigh) "max" else effort.wire)
            },
        )
    }
    val budget = ANTHROPIC_THINKING_BUDGETS.getValue(effort)
    return AnthropicThinking(
        maxTokens = budget + ANTHROPIC_OUTPUT_HEADROOM,
        thinking = buildJsonObject {
            put("type", "enabled")
            put("budget_tokens", budget)
        },
    )
}

private val ANTHROPIC_THINKING_BUDGETS = mapOf(
    ReasoningEffort.Low to 1024,
    ReasoningEffort.Medium to 4096,
    ReasoningEffort.High to 8192,
    ReasoningEffort.XHigh to 8192,
    ReasoningEffort.Max to 8192,
)

/** Output headroom added to the thinking budget for max_tokens. */
private const val ANTHROPIC_OUTPUT_HEADROOM = 8192

/** max_tokens for adaptive-thinking models: a hard cap on thinking plus answer. */
private const val ANTHROPIC_ADAPTIVE_MAX_TOKENS = 32_000
