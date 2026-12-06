package com.reciperepository.app.ai.flow

import com.reciperepository.app.ai.AiFailure
import com.reciperepository.app.ai.provider.Completion
import com.reciperepository.app.ai.provider.CompletionRequest
import com.reciperepository.app.ai.provider.ModelMessage
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.Draft
import com.reciperepository.app.data.repo.DraftRepository
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.SettingsRepository
import com.reciperepository.app.data.repo.ThumbCandidate
import com.reciperepository.app.data.repo.toAppError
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
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject

/** The longest request the Add-recipe card takes (src/ai.rs::MAX_PROMPT_CHARS). */
const val MAX_PROMPT_CHARS: Int = 4_000

private const val VIDEO_ROUTE_MESSAGE =
    "That link is a social video. Import it with the video option instead."

/**
 * Generates a recipe and stores it as a new draft (src/ai.rs::create_draft and
 * pi_recipe); an alteration turns a draft's recipe into a new draft. The video
 * import passes its cleaned evidence; a written request passes its prompt.
 */
class RecipeGenerator internal constructor(
    private val backends: AiBackends,
    private val calls: AiCalls,
    private val settings: SettingsRepository,
    private val drafts: DraftRepository,
    private val images: ImageStore,
) {

    /**
     * Generates from [prompt], or from [evidence] and the import's extra
     * [notes], and returns the new draft's id. A prompt that routes to a video
     * is refused: the import owns that flow.
     */
    suspend fun generate(prompt: String, evidence: MediaEvidence? = null, notes: String = ""): String {
        val userPrompt = if (evidence == null) requireResearchPrompt(prompt) else mediaRecipePrompt(evidence, notes)
        return generateDraft(
            userPrompt = userPrompt,
            evidenceJson = evidence?.let { AppJson.encodeToString(it) },
            attribution = evidence?.source(),
        )
    }

    /**
     * Alters the recipe a draft holds into a new draft, leaving the original
     * untouched for the cook until it expires (src/ai.rs::alter_draft).
     */
    suspend fun alter(draftId: String, instruction: String): String {
        val draft = try {
            drafts.findDraft(draftId)
        } catch (e: DataError) {
            throw e.toAppError()
        }
        val evidence = draftEvidence(draft)
        val newDraftId = generateDraft(
            userPrompt = alterationPrompt(requireAlterationInstruction(instruction), AppJson.encodeToString(draft.recipe)),
            evidenceJson = evidence?.let { draft.evidenceJson },
            attribution = evidence?.source(),
        )
        copyThumbnails(draftId, newDraftId)
        return newDraftId
    }

    /**
     * The generation half shared by a new draft and an alteration: prompts,
     * search posture, one retry, verified sources, and the stored draft.
     */
    private suspend fun generateDraft(userPrompt: String, evidenceJson: String?, attribution: Source?): String {
        val evidence = evidenceJson != null
        val backend = backends.resolve()
        val mode = backend.searchMode(generationSearchMode(searchEnabled = true, evidence))
        val systemPrompt = recipePrompt(
            generationSystemPrompt(evidence, mode, settings.measurementSystem().db),
            mode,
        )
        val generated = calls.run(backend) { attempt ->
            val completion = calls.complete(
                backend,
                CompletionRequest(
                    systemPrompt = systemPrompt,
                    messages = listOf(ModelMessage.User(userPrompt + if (attempt == 0) "" else retryGuidance(evidence, mode))),
                    reasoningEffort = backend.effort,
                    searchMode = mode,
                ),
            )
            acceptGenerated(completion, mode)
        }
        val sources = if (attribution == null) generated.sources else dedupeSources(generated.sources + attribution)
        return try {
            drafts.createDraft(generated.recipe, sources, evidenceJson = evidenceJson.orEmpty())
        } catch (e: DataError) {
            throw e.toAppError()
        }
    }

    private class Generated(val recipe: GeneratedRecipe, val sources: List<Source>)

    /** The draft's imported video evidence, or null for a prompt-made draft (src/ai.rs::parse_evidence). */
    private fun draftEvidence(draft: Draft): MediaEvidence? {
        if (draft.evidenceJson.trimUnicode().isEmpty()) return null
        return runCatching { AppJson.decodeFromString<MediaEvidence>(draft.evidenceJson) }
            .getOrElse { throw AppError.Ai() }
    }

    /** An alteration keeps the dish-photo candidates the draft already offered. */
    private suspend fun copyThumbnails(fromDraftId: String, toDraftId: String) {
        val candidates = drafts.thumbnails(fromDraftId).mapNotNull { thumbnail ->
            images.read(thumbnail.imagePath)?.let { ThumbCandidate(thumbnail.seconds, it) }
        }
        if (candidates.isNotEmpty()) drafts.storeThumbnails(toDraftId, candidates)
    }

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
    val text = requireBoundedPrompt(prompt, "Recipe idea or URL")
    return when (val route = routePrompt(text)) {
        PromptRoute.Research -> text
        is PromptRoute.Video -> throw AppError.BadRequest(VIDEO_ROUTE_MESSAGE)
        is PromptRoute.TooManyVideos -> throw AppError.BadRequest(
            "This card links ${route.count} videos. A recipe is read from one video: remove the others.",
        )
    }
}

// Port of src/ai.rs::alter_draft's required("Comments") and length checks.
/** The trimmed change instruction an alteration runs on. */
internal fun requireAlterationInstruction(instruction: String): String =
    requireBoundedPrompt(instruction, "Comments")

// Port of src/ai.rs::required and check_prompt_length.
private fun requireBoundedPrompt(value: String, name: String): String {
    val text = value.trimUnicode()
    if (text.isEmpty()) throw AppError.BadRequest("$name is required.")
    if (text.charCount() - text.count { it == '\r' } > MAX_PROMPT_CHARS) {
        throw AppError.BadRequest("Keep the request under $MAX_PROMPT_CHARS characters.")
    }
    return text
}

// Port of src/ai.rs::alteration_prompt
/** The change request for an alteration: the cook's instruction plus the recipe JSON it applies to. */
private fun alterationPrompt(instruction: String, recipeJson: String): String =
    "User requested changes:\n$instruction\n\nCurrent recipe JSON:\n$recipeJson"

