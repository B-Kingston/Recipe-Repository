package com.reciperepository.app.ai

/**
 * The search posture of a generation request (pi/recipe-worker.ts SearchMode).
 * [Grounded] must research and cite web sources, [GapFill] may research to fill
 * gaps in untrusted imported evidence, and [Off] generates without the web.
 */
enum class SearchMode {
    Off,
    Grounded,
    GapFill,
    ;

    companion object {
        /** Any other value means plain generation without the web_search tool. */
        fun parse(value: String?): SearchMode = when (value?.trim()) {
            "grounded" -> Grounded
            "gapfill" -> GapFill
            else -> Off
        }
    }
}
