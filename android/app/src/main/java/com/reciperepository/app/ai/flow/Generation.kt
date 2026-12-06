package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.provider.Completion
import com.reciperepository.app.ai.provider.CompletionRequest
import com.reciperepository.app.ai.provider.ModelMessage
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.toAppError
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.PromptRoute
import com.reciperepository.app.domain.SearchMode
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.dedupeSources
import com.reciperepository.app.domain.generationSearchMode
import com.reciperepository.app.domain.generationSystemPrompt
import com.reciperepository.app.domain.normalizeGenerated
import com.reciperepository.app.domain.recipePrompt
import com.reciperepository.app.domain.requiresSources
import com.reciperepository.app.domain.retryGuidance
import com.reciperepository.app.domain.routePrompt
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.domain.verifiedSources
import com.reciperepository.app.media.evidence.MediaEvidence
import com.reciperepository.app.media.evidence.recipePrompt as mediaRecipePrompt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

/** The longest request the Add-recipe card takes (src/ai.rs::MAX_PROMPT_CHARS). */
const val MAX_PROMPT_CHARS: Int = 4_000

private const val VIDEO_ROUTE_MESSAGE =
    "That link is a social video. Import it with the video option instead."

/**
 * Generates a recipe and stores it as a new draft (src/ai.rs::create_draft and
 * pi_recipe). The video import passes its cleaned evidence; a written request
 * passes its prompt.
 */
class RecipeGenerator internal constructor(
    private val backends: AiBackends,
    private val calls: AiCalls,
    private val settings: SettingsRepository,
    private val drafts: DraftRepository,
) {

    /**
     * Generates from [prompt], or from [evidence] and the import's extra
     * [notes], and returns the new draft's id. A prompt that routes to a video
     * is refused: the import owns that flow.
     */
    suspend fun generate(prompt: String, evidence: MediaEvidence? = null, notes: String = ""): String {
        val userPrompt = if (evidence == null) requireResearchPrompt(prompt) else mediaRecipePrompt(evidence, notes)
        val backend = backends.resolve()
        val mode = backend.searchMode(generationSearchMode(searchEnabled = true, evidence != null))
        val systemPrompt = recipePrompt(
            generationSystemPrompt(evidence != null, mode, settings.measurementSystem().db),
            mode,
        )
        val generated = calls.run(backend) { attempt ->
            val completion = calls.complete(
                backend,
                CompletionRequest(
                    systemPrompt = systemPrompt,
                    messages = listOf(ModelMessage.User(userPrompt + if (attempt == 0) "" else retryGuidance(evidence != null, mode))),
                    reasoningEffort = backend.effort,
                    searchMode = mode,
                ),
            )
            acceptGenerated(completion, mode)
        }
        val sources = if (evidence == null) generated.sources else dedupeSources(generated.sources + evidence.source())
        return try {
            drafts.createDraft(
                generated.recipe,
                sources,
                evidenceJson = evidence?.let { AppJson.encodeToString(it) }.orEmpty(),
            )
        } catch (e: DataError) {
            throw e.toAppError()
        }
    }

    private class Generated(val recipe: GeneratedRecipe, val sources: List<Source>)

    /**
     * The worker's `finishRecipe` plus the host's `parse_pi_response`: the
     * recipe object and its verified sources, or a refusal worth a retry.
     */
    private fun acceptGenerated(completion: Completion, mode: SearchMode): Generated {
        if (mode == SearchMode.Grounded && !completion.searched) {
            throw AiFailure.Output("The AI provider returned a recipe without running web search.")
        }
        val root = extractJson(completion.text) as? JsonObject
        val recipeElement = root?.get("recipe") as? JsonObject
            ?: throw AiFailure.Output("The AI provider did not return a recipe object.")
        val recipe = runCatching { AppJson.decodeFromString<GeneratedRecipe>(recipeElement.toString()) }
            .getOrElse { throw AiFailure.Output("The AI provider returned an invalid recipe.", it) }
        val citations = completion.sources.associate { it.url to it.title }
        val sources = dedupeSources(
            verifiedSources(
                root["sources"],
                citations,
                acceptUnverifiable = mode == SearchMode.GapFill && completion.searched,
            ),
        )
        if (mode.requiresSources && sources.isEmpty()) {
            throw AiFailure.Output("The AI provider did not use any valid web-search sources.")
        }
        val normalized = normalizeGenerated(recipe)
            .getOrElse { throw AiFailure.Output("The AI provider returned an incomplete recipe.", it) }
        return Generated(normalized, sources)
    }
}

// Port of src/ai.rs::check_prompt_length plus route_prompt's Add-recipe branch.
/**
 * The trimmed prompt a research generation runs on, or the Add room's own
 * refusal: empty, overlong, or holding a video link the import owns.
 */
internal fun requireResearchPrompt(prompt: String): String {
    val text = prompt.trimUnicode()
    if (text.isEmpty()) throw AppError.BadRequest("Recipe idea or URL is required.")
    if (text.charCount() - text.count { it == '\r' } > MAX_PROMPT_CHARS) {
        throw AppError.BadRequest("Keep the request under $MAX_PROMPT_CHARS characters.")
    }
    return when (val route = routePrompt(text)) {
        PromptRoute.Research -> text
        is PromptRoute.Video -> throw AppError.BadRequest(VIDEO_ROUTE_MESSAGE)
        is PromptRoute.TooManyVideos -> throw AppError.BadRequest(
            "This card links ${route.count} videos. A recipe is read from one video: remove the others.",
        )
    }
}
