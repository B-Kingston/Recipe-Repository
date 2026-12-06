package com.reciperepository.app.ai

/** A reasoning effort the cook may ask for (pi/recipe-worker.ts ReasoningEffort). */
enum class ReasoningEffort(val wire: String) {
    Low("low"),
    Medium("medium"),
    High("high"),
    XHigh("xhigh"),
    Max("max"),
    ;

    companion object {
        /**
         * A request's effort: missing or blank means the host default ("low"),
         * and anything else is rejected so a mistyped setting fails loudly
         * instead of silently running at a different effort than the user chose.
         */
        fun parse(value: String?): ReasoningEffort {
            val effort = value?.trim()?.lowercase().orEmpty()
            if (effort.isEmpty()) return Low
            return entries.firstOrNull { it.wire == effort }
                ?: throw AiFailure.Configuration("Invalid reasoningEffort: ${value.orEmpty()}")
        }
    }
}
