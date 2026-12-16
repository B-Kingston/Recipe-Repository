package com.reciperepository.app.data.repo

import androidx.room.withTransaction
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.DraftEntity
import com.reciperepository.app.data.db.DraftThumbnailEntity
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ChartRecipe
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.SnapshotIngredient
import com.reciperepository.app.domain.SnapshotStep
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.stamp
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.Duration
import java.time.Instant

/** How long an unsaved generated recipe lives. */
const val DRAFT_HOURS: Long = 24

/** A generated recipe awaiting the cook's Save, with what it was built from. */
data class Draft(
    val id: String,
    val recipe: GeneratedRecipe,
    val sources: List<Source>,
    val evidenceJson: String,
    val createdAt: String,
    val expiresAt: String,
)

/** A draft photo candidate; [imagePath] is a bare file name in ImageStore. */
data class DraftThumbnail(val index: Int, val seconds: Long, val imagePath: String)

/**
 * Expiring generated recipes. Applying one creates a new recipe and consumes
 * the draft in the same transaction, as src/ai.rs's apply_draft does.
 */
class DraftRepository(
    private val db: AppDatabase,
    private val images: ImageStore,
    private val recipes: RecipeRepository,
) {
    private val drafts = db.draftDao()

    /** Stores a validated generated recipe for [DRAFT_HOURS] hours; returns its id. */
    suspend fun createDraft(
        recipe: GeneratedRecipe,
        sources: List<Source>,
        evidenceJson: String = "",
    ): String {
        deleteExpired()
        val now = Instant.now()
        val id = newId()
        drafts.insert(
            DraftEntity(
                id = id,
                recipeJson = AppJson.encodeToString(recipe),
                sourcesJson = AppJson.encodeToString(sources),
                evidenceJson = evidenceJson,
                createdAt = stamp(now),
                expiresAt = stamp(now.plus(Duration.ofHours(DRAFT_HOURS))),
            ),
        )
        return id
    }

    /** A live draft; an expired one is not found. */
    suspend fun findDraft(id: String): Draft =
        (drafts.find(id, stamp()) ?: throw DataError.NotFound).toDraft()

    /** Deletes expired drafts and their candidate photos; returns how many drafts went. */
    suspend fun deleteExpired(now: Instant = Instant.now()): Int {
        val (paths, removed) = db.withTransaction {
            val ids = drafts.expired(stamp(now))
            if (ids.isEmpty()) {
                emptyList<String>() to 0
            } else {
                val paths = drafts.thumbnailPaths(ids)
                drafts.deleteThumbnailsForDrafts(ids)
                paths to drafts.deleteAll(ids)
            }
        }
        images.delete(paths)
        return removed
    }

    /** Discards a draft; a missing one is already gone. */
    suspend fun cancel(id: String) {
        val paths = db.withTransaction {
            val paths = drafts.thumbnails(id).map { it.imagePath }
            drafts.deleteThumbnails(id)
            drafts.delete(id)
            paths
        }
        images.delete(paths)
    }

    suspend fun storeThumbnails(draftId: String, candidates: List<ThumbCandidate>) {
        val stored = candidates.mapIndexed { index, candidate ->
            StoredCandidate(index, candidate.seconds, images.store(candidate.jpeg))
        }
        var installed = false
        var replaced: List<String> = emptyList()
        try {
            db.withTransaction {
                if (drafts.findAny(draftId) == null) return@withTransaction
                replaced = drafts.thumbnails(draftId).map { it.imagePath }
                drafts.deleteThumbnails(draftId)
                drafts.insertThumbnails(
                    stored.map {
                        DraftThumbnailEntity(draftId, it.index, it.seconds, it.path)
                    },
                )
                installed = true
            }
        } catch (error: Throwable) {
            images.delete(stored.map { it.path })
            throw error
        }
        if (installed) {
            images.delete(replaced)
        } else {
            images.delete(stored.map { it.path })
        }
    }

    /** Candidate photos of a live draft, in storage order. */
    suspend fun thumbnails(draftId: String): List<DraftThumbnail> {
        if (drafts.find(draftId, stamp()) == null) return emptyList()
        return drafts.thumbnails(draftId).map { DraftThumbnail(it.idx, it.seconds, it.imagePath) }
    }

    /**
     * Saves a draft as a new recipe, copying the chosen candidate as its dish
     * photo and deleting the draft in the same transaction. Returns the new
     * recipe id.
     */
    suspend fun applyDraft(id: String, thumbnailIndex: Int? = null): String {
        val draft = findDraft(id)
        val recipeId = newId()
        var chosenPath: String? = null
        var candidates: List<String> = emptyList()
        db.withTransaction {
            candidates = drafts.thumbnails(id).map { it.imagePath }
            chosenPath = thumbnailIndex?.let { index -> drafts.thumbnail(id, index)?.imagePath }
            recipes.insertRecipe(
                recipeId = recipeId,
                title = draft.recipe.title,
                plateName = draft.recipe.plateName,
                description = draft.recipe.description,
                servings = draft.recipe.servings,
                servingChoices = draft.recipe.servingChoices,
                prepMinutes = draft.recipe.prepMinutes,
                cookMinutes = draft.recipe.cookMinutes,
                chartJson = AppJson.encodeToString(ChartRecipe.fromGenerated(draft.recipe)),
                thumbnailPath = chosenPath,
                ingredients = draft.recipe.ingredients.map {
                    SnapshotIngredient(it.name, it.quantity, it.unit, it.optional)
                },
                steps = draft.recipe.steps.map { SnapshotStep(it.text, it.ingredients) },
                recipeSources = draft.sources,
            )
            drafts.deleteThumbnails(id)
            // Another Save of the same draft finished first: this one saves nothing.
            if (drafts.delete(id) == 0) throw DataError.NotFound
        }
        val kept = chosenPath
        images.delete(candidates.filter { it != kept })
        return recipeId
    }

    private fun DraftEntity.toDraft(): Draft {
        val recipe = runCatching { AppJson.decodeFromString<GeneratedRecipe>(recipeJson) }
            .getOrElse { throw DataError.Invalid("Stored draft is invalid: ${it.message}") }
        val sources = runCatching { AppJson.decodeFromString<List<Source>>(sourcesJson) }
            .getOrElse { throw DataError.Invalid("Stored draft is invalid: ${it.message}") }
        return Draft(id, recipe, sources, evidenceJson, createdAt, expiresAt)
    }

    private class StoredCandidate(val index: Int, val seconds: Long, val path: String)
}
