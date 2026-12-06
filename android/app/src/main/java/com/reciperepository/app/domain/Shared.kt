package com.reciperepository.app.domain

import kotlinx.serialization.json.JsonObject

/*
 * Vocabulary shared by settings, prompts and the AI clients. One definition each;
 * change only with the orchestrator.
 */

/** A reasoning effort the cook may choose (pi/recipe-worker.ts `ReasoningEffort`). */
enum class ReasoningEffort(val wire: String) {
    Low("low"),
    Medium("medium"),
    High("high"),
    XHigh("xhigh"),
    Max("max"),
    ;

    companion object {
        /** The effort named by [wire], or null for anything else; callers decide the fallback. */
        fun fromWire(wire: String?): ReasoningEffort? {
            val value = wire?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == value }
        }
    }
}

/** How a generation uses web search (pi/recipe-worker.ts `SearchMode`, src/ai.rs `SearchMode`). */
enum class SearchMode(val wire: String) {
    /** No search tool; the model answers from knowledge alone. */
    Off("off"),

    /** Research first; the reply must cite web-search sources. */
    Grounded("grounded"),

    /** Evidence was supplied; search only fills gaps in it. */
    GapFill("gapfill"),
    ;

    companion object {
        fun fromWire(wire: String?): SearchMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** A function tool offered to the model: JSON-schema [parameters], as both APIs take them. */
data class ToolDefinition(val name: String, val description: String, val parameters: JsonObject)

/**
 * The base URL at which each native spec has its provider's hosted web search
 * (src/ai.rs `endpoint_has_web_search`). Any other base URL generates with search off.
 */
val NATIVE_SEARCH_BASE_URLS: Map<String, String> = mapOf(
    "openai" to "https://api.openai.com/v1",
    "anthropic" to "https://api.anthropic.com",
)
