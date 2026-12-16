package com.reciperepository.app.data.repo

import androidx.room.withTransaction
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.BlockEntity
import com.reciperepository.app.data.db.BlockWithIngredients
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatMessageEntity
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.db.NoteEntity
import com.reciperepository.app.data.db.RecipeEntity
import com.reciperepository.app.data.db.RecipeWithBlocks
import com.reciperepository.app.data.db.RecipeWithContent
import com.reciperepository.app.data.db.SourceEntity
import com.reciperepository.app.data.db.StepIngredientEntity
import com.reciperepository.app.data.db.ThumbnailCandidateEntity
import com.reciperepository.app.data.db.VersionCounterEntity
import com.reciperepository.app.data.db.VersionDetailRow
import com.reciperepository.app.data.db.VersionEntity
import com.reciperepository.app.data.db.VersionExportRow
import com.reciperepository.app.data.db.VersionSummaryRow
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.ChartRecipe
import com.reciperepository.app.domain.GeneratedRecipe
import com.reciperepository.app.domain.ImportRecipe
import com.reciperepository.app.domain.ImportVersion
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.SnapshotIngredient
import com.reciperepository.app.domain.SnapshotStep
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.TransferChat
import com.reciperepository.app.domain.TransferIngredient
import com.reciperepository.app.domain.TransferNote
import com.reciperepository.app.domain.TransferRecipe
import com.reciperepository.app.domain.TransferSource
import com.reciperepository.app.domain.TransferStep
import com.reciperepository.app.domain.TransferVersion
import com.reciperepository.app.domain.encodeServingChoices
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.parseServingChoices
import com.reciperepository.app.domain.servingChoices
import com.reciperepository.app.domain.stamp
import com.reciperepository.app.domain.trimUnicode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.encodeToJsonElement
import java.util.Base64

/** One block of a recipe, as the edit forms and the page read it. */
data class Block(
    val id: String,
    val section: Section,
    val position: Long,
    val text: String,
    val quantity: String,
    val unit: String,
    val optional: Boolean,
)

/** A step with the ingredient lines saved against it. */
data class Step(
    val id: String,
    val position: Long,
    val text: String,
    val ingredients: List<String>,
)

/** A recipe with everything the recipe page renders. */
data class RecipeDetail(
    val id: String,
    val title: String,
    val description: String,
    val servings: Long?,
    val servingChoices: List<Long>,
    val prepMinutes: Long?,
    val cookMinutes: Long?,
    val chartJson: String,
    val plateName: String,
    val folder: String,
    val cuisine: String,
    /** The bare image file name, or null without a dish photo. */
    val thumbnailPath: String?,
    val createdAt: String,
    val updatedAt: String,
    val ingredients: List<Block>,
    val steps: List<Step>,
    val sources: List<Source>,
)

/**
 * The detail form's fields, as updateRecipe takes them. [plateName] is the
 * cleaned plate name (one or two words, at most the domain limit) or empty.
 */
data class RecipeDetails(
    val title: String,
    val description: String = "",
    val servings: Long? = null,
    val prepMinutes: Long? = null,
    val cookMinutes: Long? = null,
    val plateName: String = "",
)

/**
 * One block edit. [stepIngredients] is a step's saved ingredient lines; it is
 * ignored for ingredients, as [quantity] and [unit] are for steps.
 */
data class BlockEdit(
    val text: String,
    val quantity: String = "",
    val unit: String = "",
    val optional: Boolean = false,
    val stepIngredients: List<String> = emptyList(),
)

enum class BlockMove(val delta: Long) { Up(-1), Down(1) }

/** A dish-photo candidate as the media pipeline hands it over. */
class ThumbCandidate(val seconds: Long, val jpeg: ByteArray)

/** A stored dish-photo candidate for a saved recipe; [imagePath] is a bare file name. */
data class ThumbnailCandidate(val index: Int, val seconds: Long, val imagePath: String)

/** One recipe as library search reads it: its ticket and every block. */
data class RecipeSource(val card: LibraryCard, val blocks: List<Block>)

data class VersionSummary(val version: Long, val label: String, val createdAt: String) {
    val createdDisplay: String get() = displayTimestamp(createdAt)
}

data class VersionDetail(
    val version: Long,
    val label: String,
    val createdAt: String,
    val snapshot: RecipeSnapshot,
)

/**
 * Recipes, blocks, versions, and dish photos. Ports src/recipes.rs minus
 * owner scoping: every write bumps updated_at, records a version where the
 * server does, and invalidates the AI chart on a manual block edit.
 */
class RecipeRepository(
    private val db: AppDatabase,
    private val images: ImageStore,
) {
    private val recipeDao = db.recipeDao()
    private val blockDao = db.blockDao()
    private val sourceDao = db.sourceDao()
    private val versionDao = db.versionDao()
    private val thumbnailDao = db.thumbnailDao()
    private val noteDao = db.noteDao()
    private val chatDao = db.chatDao()

    /** The library, filed A to Z, with added dates and ingredient lines. */
    fun observeLibrary(): Flow<List<LibraryCard>> =
        recipeDao.observeWithBlocks().map { rows ->
            stampAdded(fileAToZ(rows.map { it.toCard() }))
        }

    /** Every recipe with all its blocks, for the in-memory library search. */
    fun observeSearchSources(): Flow<List<RecipeSource>> =
        recipeDao.observeWithBlocks().map { rows ->
            rows.map { RecipeSource(it.toCard(), it.blocks.map { block -> block.toBlock() }) }
        }

    fun observeRecipe(id: String): Flow<RecipeDetail?> =
        recipeDao.observeWithContent(id).map { it?.toDetail() }

    /** The recipe's last change stamp, re-emitted only when it moves; null once deleted. */
    fun observeUpdatedAt(id: String): Flow<String?> =
        recipeDao.observeUpdatedAt(id).distinctUntilChanged()

    suspend fun recipe(id: String): RecipeDetail =
        recipeDao.findWithContent(id)?.toDetail() ?: throw DataError.NotFound

    suspend fun recipeSnapshot(id: String): RecipeSnapshot =
        db.withTransaction { snapshotInTransaction(id) }

    /**
     * Saves a validated, normalised generated recipe as a new one, with a
     * version and a search row.
     */
    suspend fun createRecipe(
        recipe: GeneratedRecipe,
        sources: List<Source> = emptyList(),
        chart: ChartRecipe = ChartRecipe.fromGenerated(recipe),
        thumbnailPath: String? = null,
    ): String {
        val id = newId()
        db.withTransaction {
            insertRecipe(
                recipeId = id,
                title = recipe.title,
                plateName = recipe.plateName,
                description = recipe.description,
                servings = recipe.servings,
                servingChoices = recipe.servingChoices,
                prepMinutes = recipe.prepMinutes,
                cookMinutes = recipe.cookMinutes,
                chartJson = AppJson.encodeToString(chart),
                thumbnailPath = thumbnailPath,
                ingredients = recipe.ingredients.map {
                    SnapshotIngredient(it.name, it.quantity, it.unit, it.optional)
                },
                steps = recipe.steps.map { SnapshotStep(it.text, it.ingredients) },
                recipeSources = sources,
            )
        }
        return id
    }

    /**
     * Saves checked import entries (photos already normalised) as new recipes in one
     * transaction: any failure saves nothing. Each gets its dish photo, its imported versions
     * with their numbers, an "Imported from JSON" version on top, then its chat and notes.
     * Photo files are written first and removed again if the transaction fails.
     */
    suspend fun importRecipes(entries: List<ImportRecipe>) {
        val stored = ArrayList<String>()
        try {
            val dishPhotos = entries.map { entry -> entry.photo?.let { images.store(it).also(stored::add) } }
            val notePhotos = entries.map { entry ->
                entry.notes.map { note -> note.photo?.let { images.store(it).also(stored::add) } }
            }
            db.withTransaction {
                entries.forEachIndexed { index, entry ->
                    val recipeId = newId()
                    insertRecipe(
                        recipeId = recipeId,
                        title = entry.title,
                        plateName = entry.plateName,
                        description = entry.description,
                        servings = entry.servings,
                        servingChoices = entry.servingChoices,
                        prepMinutes = entry.prepMinutes,
                        cookMinutes = entry.cookMinutes,
                        chartJson = "",
                        thumbnailPath = dishPhotos[index],
                        ingredients = entry.ingredients,
                        steps = entry.steps,
                        recipeSources = entry.sources,
                        folder = entry.folder,
                        cuisine = entry.cuisine,
                        versionLabel = "Imported from JSON",
                        priorVersions = entry.versions,
                    )
                    insertConversation(recipeId, entry, notePhotos[index])
                }
            }
        } catch (error: Throwable) {
            images.delete(stored)
            throw error
        }
    }

    /** An imported recipe's chat rows (file order, no proposals) and notes linked to them. */
    private suspend fun insertConversation(recipeId: String, entry: ImportRecipe, notePhotos: List<String?>) {
        val chatIds = entry.chat.map { message ->
            val id = newId()
            chatDao.insert(
                ChatMessageEntity(
                    id = id,
                    recipeId = recipeId,
                    role = ChatRole.entries.first { it.db == message.role },
                    content = message.content,
                    status = ChatStatus.entries.first { it.db == message.status },
                    changeLabel = message.changeLabel,
                    changeState = ChangeState.entries.first { it.db == message.changeState },
                    proposalJson = "",
                    proposalBase = "",
                    sourcesJson = if (message.sources.isEmpty()) "" else AppJson.encodeToString(message.sources),
                    createdAt = message.createdAt,
                ),
            )
            id
        }
        entry.notes.forEachIndexed { position, note ->
            noteDao.insert(
                NoteEntity(
                    id = newId(),
                    recipeId = recipeId,
                    version = note.version,
                    body = note.body,
                    photoPath = notePhotos[position],
                    chatMessageId = note.chatMessage?.let { chatIds[it] },
                    createdAt = note.createdAt,
                    updatedAt = note.updatedAt,
                ),
            )
        }
    }

    /**
     * The recipes in the interchange shape, A to Z by title, or just [recipeId]: each with
     * its dish photo, versions, settled chat, and notes. A fixed number of queries whatever
     * the library size; the photo files are read after them.
     */
    suspend fun exportRecipes(recipeId: String? = null): List<TransferRecipe> {
        val data = db.withTransaction {
            val rows = recipeDao.forExport(recipeId)
            if (recipeId != null && rows.isEmpty()) throw DataError.NotFound
            ExportRows(
                recipes = rows,
                blocks = blockDao.forExport(recipeId).groupBy { it.recipeId },
                lines = blockDao.stepUsesForExport(recipeId).groupBy({ it.stepId }, { it.text }),
                sources = sourceDao.forExport(recipeId).groupBy { it.recipeId },
                versions = versionDao.forExport(recipeId).groupBy { it.recipeId },
                chat = chatDao.forExport(recipeId).groupBy { it.recipeId },
                notes = noteDao.forExport(recipeId).groupBy { it.recipeId },
            )
        }
        return data.recipes.map { recipe ->
            val (ingredients, steps) = data.blocks[recipe.id].orEmpty().partition {
                it.section == Section.Ingredient
            }
            val chat = data.chat[recipe.id].orEmpty()
            val chatIndex = chat.withIndex().associate { (index, message) -> message.id to index.toLong() }
            TransferRecipe(
                title = recipe.title,
                plateName = recipe.plateName,
                description = recipe.description,
                servings = recipe.servings,
                servingChoices = servingChoices(
                    recipe.servings,
                    parseServingChoices(recipe.servingChoicesJson),
                ),
                prepMinutes = recipe.prepMinutes,
                cookMinutes = recipe.cookMinutes,
                folder = recipe.folder,
                cuisine = recipe.cuisine,
                ingredients = ingredients.map {
                    TransferIngredient(it.text, it.quantity, it.unit, it.optional)
                },
                steps = steps.map { TransferStep(it.text, data.lines[it.id].orEmpty()) },
                sources = data.sources[recipe.id].orEmpty().map { TransferSource(it.title, it.url) },
                photo = encodedPhoto(recipe.thumbnailPath),
                versions = data.versions[recipe.id].orEmpty().map { version ->
                    TransferVersion(
                        version.version,
                        version.label,
                        version.createdAt,
                        AppJson.encodeToJsonElement(AppJson.decodeFromString<RecipeSnapshot>(version.snapshot)),
                    )
                },
                chat = chat.map { message ->
                    TransferChat(
                        role = message.role.db,
                        content = message.content,
                        status = message.status.db,
                        changeLabel = message.changeLabel,
                        // A change still drafting or awaiting review travels as discarded.
                        changeState = when (message.changeState) {
                            ChangeState.Drafting, ChangeState.Ready -> ChangeState.Discarded.db
                            else -> message.changeState.db
                        },
                        sources = chatSources(message.sourcesJson),
                        createdAt = message.createdAt,
                    )
                },
                notes = data.notes[recipe.id].orEmpty().map { note ->
                    TransferNote(
                        version = note.version,
                        body = note.body,
                        photo = encodedPhoto(note.photoPath),
                        chatMessage = note.chatMessageId?.let { chatIndex[it] },
                        createdAt = note.createdAt,
                        updatedAt = note.updatedAt,
                    )
                },
            )
        }
    }

    private class ExportRows(
        val recipes: List<RecipeEntity>,
        val blocks: Map<String, List<BlockEntity>>,
        val lines: Map<String, List<String>>,
        val sources: Map<String, List<SourceEntity>>,
        val versions: Map<String, List<VersionExportRow>>,
        val chat: Map<String, List<ChatMessageEntity>>,
        val notes: Map<String, List<NoteEntity>>,
    )

    /** The stored photo file as standard base64; null without one (or when the file is gone). */
    private suspend fun encodedPhoto(path: String?): String? =
        path?.let { images.read(it) }?.let { Base64.getEncoder().encodeToString(it) }

    private fun chatSources(json: String): List<TransferSource> =
        if (json.isEmpty()) {
            emptyList()
        } else {
            runCatching { AppJson.decodeFromString<List<Source>>(json) }
                .getOrDefault(emptyList())
                .map { TransferSource(it.title, it.url) }
        }

    /** Updates the details; an unchanged form records nothing. */
    suspend fun updateRecipe(id: String, details: RecipeDetails): Boolean {
        val title = details.title.trimUnicode()
        if (title.isEmpty()) throw DataError.Invalid("Recipe title is required.")
        val plateName = details.plateName
        val description = details.description.trimUnicode()
        requireValidNumbers(details)
        var changed = false
        db.withTransaction {
            val recipe = requireRecipe(id)
            if (recipe.title == title &&
                recipe.plateName == plateName &&
                recipe.description == description &&
                recipe.servings == details.servings &&
                recipe.prepMinutes == details.prepMinutes &&
                recipe.cookMinutes == details.cookMinutes
            ) {
                return@withTransaction
            }
            ensureHistory(id)
            recipeDao.updateDetails(
                id = id,
                title = title,
                plateName = plateName,
                description = description,
                servings = details.servings,
                prepMinutes = details.prepMinutes,
                cookMinutes = details.cookMinutes,
                updatedAt = stamp(),
            )
            recordVersion(id, "Details edited")
            changed = true
        }
        return changed
    }

    suspend fun addBlock(recipeId: String, section: Section, edit: BlockEdit): String {
        val text = requiredBlockText(edit)
        val blockId = newId()
        db.withTransaction {
            requireRecipe(recipeId)
            ensureHistory(recipeId)
            val position = blockDao.nextPosition(recipeId, section)
            val ingredient = section == Section.Ingredient
            blockDao.insert(
                BlockEntity(
                    id = blockId,
                    recipeId = recipeId,
                    section = section,
                    position = position,
                    text = text,
                    quantity = if (ingredient) edit.quantity.trimUnicode() else "",
                    unit = if (ingredient) edit.unit.trimUnicode() else "",
                    optional = edit.optional,
                ),
            )
            if (section == Section.Step) replaceStepUses(blockId, edit.stepIngredients)
            finishBlockChange(recipeId, blockLabel(section, "added"))
        }
        return blockId
    }

    /** Saves one block; false when the form matched what was stored. */
    suspend fun updateBlock(recipeId: String, blockId: String, edit: BlockEdit): Boolean {
        val text = requiredBlockText(edit)
        var changed = false
        db.withTransaction {
            val block = blockDao.find(recipeId, blockId) ?: throw DataError.NotFound
            if (!blockEditDiffers(block, text, edit)) return@withTransaction
            saveBlockEdit(recipeId, block, text, edit)
            changed = true
        }
        return changed
    }

    /**
     * Moves a block one place within its section. A submitted edit that differs
     * is saved first, as the server's move buttons post the whole form.
     */
    suspend fun moveBlock(
        recipeId: String,
        blockId: String,
        direction: BlockMove,
        edit: BlockEdit? = null,
    ): Boolean {
        var changed = false
        db.withTransaction {
            val block = blockDao.find(recipeId, blockId) ?: throw DataError.NotFound
            if (edit != null) {
                val text = edit.text.trimUnicode()
                if (text.isNotEmpty() && blockEditDiffers(block, text, edit)) {
                    saveBlockEdit(recipeId, block, text, edit)
                    changed = true
                }
            }
            val target = block.position + direction.delta
            if (target >= 0) {
                val neighbor = blockDao.idAt(recipeId, block.section, target)
                if (neighbor != null) {
                    ensureHistory(recipeId)
                    blockDao.setPosition(blockId, -1)
                    blockDao.setPosition(neighbor, block.position)
                    blockDao.setPosition(blockId, target)
                    finishBlockChange(recipeId, blockLabel(block.section, "reordered"))
                    changed = true
                }
            }
        }
        return changed
    }

    suspend fun deleteBlock(recipeId: String, blockId: String) {
        db.withTransaction {
            val block = blockDao.find(recipeId, blockId) ?: throw DataError.NotFound
            ensureHistory(recipeId)
            blockDao.delete(blockId)
            renumberSection(recipeId, block.section)
            finishBlockChange(recipeId, blockLabel(block.section, "deleted"))
        }
    }

    /** Deletes a recipe; its photo files go once the cascade has committed. */
    suspend fun deleteRecipe(id: String) {
        var files: List<String> = emptyList()
        db.withTransaction {
            val recipe = requireRecipe(id)
            val candidates = thumbnailDao.forRecipe(id)
            files = listOfNotNull(recipe.thumbnailPath) +
                candidates.map { it.imagePath } +
                noteDao.photoPaths(id)
            thumbnailDao.deleteForRecipe(id)
            recipeDao.delete(id)
        }
        images.delete(files)
    }

    /**
     * Files a recipe in a folder and cuisine; not an edit, so updated_at and
     * the version history stay put.
     */
    suspend fun setRecipePin(id: String, folder: String, cuisine: String) {
        db.withTransaction {
            if (recipeDao.updatePin(id, folder, cuisine) == 0) throw DataError.NotFound
        }
    }

    suspend fun versions(id: String): List<VersionSummary> =
        versionDao.list(id).map { it.toSummary() }

    fun observeVersions(id: String): Flow<List<VersionSummary>> =
        versionDao.observe(id).map { rows -> rows.map { it.toSummary() } }

    suspend fun findVersion(id: String, version: Long): VersionDetail {
        val row = versionDao.find(id, version) ?: throw DataError.NotFound
        return row.toDetail()
    }

    /** Makes a saved version current; false when it already was. */
    suspend fun restoreVersion(id: String, version: Long): Boolean {
        var changed = false
        db.withTransaction {
            val detail = (versionDao.find(id, version) ?: throw DataError.NotFound).toDetail()
            val current = snapshotInTransaction(id)
            val restored = if (detail.snapshot.plateName == null) {
                detail.snapshot.copy(
                    plateName = if (detail.snapshot.title == current.title) {
                        current.plateName
                    } else {
                        ""
                    },
                )
            } else {
                detail.snapshot
            }
            if (current == restored) return@withTransaction
            recipeDao.updateDetails(
                id = id,
                title = restored.title,
                plateName = restored.plateName.orEmpty(),
                description = restored.description,
                servings = restored.servings,
                prepMinutes = restored.prepMinutes,
                cookMinutes = restored.cookMinutes,
                updatedAt = stamp(),
            )
            blockDao.deleteForRecipe(id)
            insertBlocks(id, restored.ingredients, restored.steps)
            recipeDao.invalidateChart(id)
            recordVersion(id, "Restored version ${detail.version}")
            changed = true
        }
        return changed
    }

    /** Deletes a saved version; the newest is the recipe as it is now. */
    suspend fun deleteVersion(id: String, version: Long) {
        db.withTransaction {
            if (versionDao.maxVersion(id) == version) {
                throw DataError.Invalid(
                    "The newest version is the recipe as it is now, so it stays in the history.",
                )
            }
            if (versionDao.delete(id, version) == 0) throw DataError.NotFound
        }
    }

    /** The version matching the recipe now, recording "Original recipe" if needed. */
    suspend fun currentVersion(id: String): Long {
        var version = 0L
        db.withTransaction {
            requireRecipe(id)
            ensureHistory(id)
            version = versionDao.maxVersion(id)
                ?: throw DataError.Invalid("The recipe has no version history.")
        }
        return version
    }

    suspend fun thumbnailCandidates(id: String): List<ThumbnailCandidate> =
        thumbnailDao.forRecipe(id).map { ThumbnailCandidate(it.idx, it.seconds, it.imagePath) }

    fun observeThumbnailCandidates(id: String): Flow<List<ThumbnailCandidate>> =
        thumbnailDao.observe(id).map { rows ->
            rows.map { ThumbnailCandidate(it.idx, it.seconds, it.imagePath) }
        }

    /** Replaces a recipe's pending dish-photo candidates with [candidates]. */
    suspend fun storeThumbnailCandidates(recipeId: String, candidates: List<ThumbCandidate>) {
        val stored = candidates.mapIndexed { index, candidate ->
            StoredCandidate(index, candidate.seconds, images.store(candidate.jpeg))
        }
        var installed = false
        var replaced: List<String> = emptyList()
        try {
            db.withTransaction {
                if (recipeDao.find(recipeId) == null) return@withTransaction
                replaced = thumbnailDao.forRecipe(recipeId).map { it.imagePath }
                thumbnailDao.deleteForRecipe(recipeId)
                thumbnailDao.insert(
                    stored.map {
                        ThumbnailCandidateEntity(recipeId, it.index, it.seconds, it.path)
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

    /** Makes candidate [index] the dish photo and drops the other candidates. */
    suspend fun chooseThumbnail(recipeId: String, index: Int) {
        var chosen: String? = null
        var replaced: List<String> = emptyList()
        var candidates: List<String> = emptyList()
        db.withTransaction {
            val recipe = requireRecipe(recipeId)
            val rows = thumbnailDao.forRecipe(recipeId)
            val candidate = rows.firstOrNull { it.idx == index } ?: throw DataError.NotFound
            replaced = listOfNotNull(recipe.thumbnailPath)
            candidates = rows.map { it.imagePath }
            chosen = candidate.imagePath
            recipeDao.updateThumbnailPath(recipeId, candidate.imagePath)
            thumbnailDao.deleteForRecipe(recipeId)
        }
        val chosenPath = chosen
        images.delete((replaced + candidates).filter { it != chosenPath })
    }

    /** Drops pending candidates without touching the current photo. */
    suspend fun discardThumbnails(recipeId: String) {
        var paths: List<String> = emptyList()
        db.withTransaction {
            requireRecipe(recipeId)
            paths = thumbnailDao.forRecipe(recipeId).map { it.imagePath }
            thumbnailDao.deleteForRecipe(recipeId)
        }
        images.delete(paths)
    }

    /** Clears the dish photo and any pending candidates. */
    suspend fun removeThumbnail(recipeId: String) {
        var files: List<String> = emptyList()
        db.withTransaction {
            val recipe = requireRecipe(recipeId)
            val candidates = thumbnailDao.forRecipe(recipeId).map { it.imagePath }
            files = listOfNotNull(recipe.thumbnailPath) + candidates
            thumbnailDao.deleteForRecipe(recipeId)
            recipeDao.updateThumbnailPath(recipeId, null)
        }
        images.delete(files)
    }

    /** Saves an already-normalised JPEG as the dish photo, replacing the candidates. */
    suspend fun uploadThumbnail(recipeId: String, jpeg: ByteArray) {
        val path = images.store(jpeg)
        var files: List<String> = emptyList()
        try {
            db.withTransaction {
                val recipe = requireRecipe(recipeId)
                val candidates = thumbnailDao.forRecipe(recipeId).map { it.imagePath }
                files = listOfNotNull(recipe.thumbnailPath) + candidates
                thumbnailDao.deleteForRecipe(recipeId)
                recipeDao.updateThumbnailPath(recipeId, path)
            }
        } catch (error: Throwable) {
            images.delete(listOf(path))
            throw error
        }
        images.delete(files)
    }

    // ---- writes shared with DraftRepository and ChatRepository ----

    /**
     * Inserts a whole recipe inside the caller's transaction, with its first
     * version ([versionLabel]) and search row.
     */
    internal suspend fun insertRecipe(
        recipeId: String,
        title: String,
        plateName: String,
        description: String,
        servings: Long?,
        servingChoices: List<Long>,
        prepMinutes: Long?,
        cookMinutes: Long?,
        chartJson: String,
        thumbnailPath: String?,
        ingredients: List<SnapshotIngredient>,
        steps: List<SnapshotStep>,
        recipeSources: List<Source>,
        folder: String = "",
        cuisine: String = "",
        versionLabel: String = "Recipe created with AI",
        priorVersions: List<ImportVersion> = emptyList(),
    ) {
        val now = stamp()
        recipeDao.insert(
            RecipeEntity(
                id = recipeId,
                title = title,
                description = description,
                servings = servings,
                prepMinutes = prepMinutes,
                cookMinutes = cookMinutes,
                createdAt = now,
                updatedAt = now,
                chartJson = chartJson,
                plateName = plateName,
                folder = folder,
                cuisine = cuisine,
                thumbnailPath = thumbnailPath,
                servingChoicesJson = encodeServingChoices(
                    com.reciperepository.app.domain.servingChoices(servings, servingChoices),
                ),
            ),
        )
        insertBlocks(recipeId, ingredients, steps)
        recipeSources.forEachIndexed { position, source ->
            sourceDao.insert(
                SourceEntity(newId(), recipeId, position.toLong(), source.title, source.url),
            )
        }
        // Imported history keeps its numbers; the first version recorded here goes on top.
        priorVersions.forEach { prior ->
            versionDao.insert(
                VersionEntity(
                    id = newId(),
                    recipeId = recipeId,
                    version = prior.version,
                    label = prior.label,
                    snapshot = AppJson.encodeToString(prior.snapshot),
                    createdAt = prior.createdAt,
                ),
            )
        }
        priorVersions.lastOrNull()?.let { versionDao.putCounter(VersionCounterEntity(recipeId, it.version)) }
        recordVersion(recipeId, versionLabel)
    }

    /** Records a version of the recipe's current content in the caller's transaction. */
    internal suspend fun recordVersion(recipeId: String, label: String) {
        val snapshot = snapshotInTransaction(recipeId)
        val next = (versionDao.lastVersion(recipeId) ?: 0) + 1
        versionDao.putCounter(VersionCounterEntity(recipeId, next))
        versionDao.insert(
            VersionEntity(
                id = newId(),
                recipeId = recipeId,
                version = next,
                label = label,
                snapshot = AppJson.encodeToString(snapshot),
                createdAt = stamp(),
            ),
        )
    }

    /** Records the pre-change state once, before the recipe's first edit. */
    internal suspend fun ensureHistory(recipeId: String) {
        if (versionDao.count(recipeId) == 0) recordVersion(recipeId, "Original recipe")
    }

    /** Reads the recipe's content snapshot inside the caller's transaction. */
    internal suspend fun snapshotInTransaction(recipeId: String): RecipeSnapshot {
        val recipe = requireRecipe(recipeId)
        val rows = blockDao.blocks(recipeId)
        val uses = blockDao.stepUsesForRecipe(recipeId).groupBy({ it.stepId }, { it.text })
        return RecipeSnapshot(
            schemaVersion = 1,
            title = recipe.title,
            plateName = recipe.plateName,
            description = recipe.description,
            servings = recipe.servings,
            prepMinutes = recipe.prepMinutes,
            cookMinutes = recipe.cookMinutes,
            ingredients = rows
                .filter { it.section == Section.Ingredient }
                .sortedBy { it.position }
                .map { SnapshotIngredient(it.text, it.quantity, it.unit, it.optional) },
            steps = rows
                .filter { it.section == Section.Step }
                .sortedBy { it.position }
                .map { SnapshotStep(it.text, uses[it.id].orEmpty()) },
        )
    }

    /** Replaces a step's ingredient lines inside the caller's transaction. */
    internal suspend fun replaceStepUses(stepId: String, lines: List<String>) {
        blockDao.deleteStepUses(stepId)
        val normalized = normalizeLines(lines)
        if (normalized.isEmpty()) return
        blockDao.insertStepUses(
            normalized.mapIndexed { position, text ->
                StepIngredientEntity(newId(), stepId, position.toLong(), text)
            },
        )
    }

    // ---- internals ----

    internal suspend fun requireRecipe(id: String): RecipeEntity =
        recipeDao.find(id) ?: throw DataError.NotFound

    private fun requiredBlockText(edit: BlockEdit): String {
        val text = edit.text.trimUnicode()
        if (text.isEmpty()) throw DataError.Invalid("Block text is required.")
        return text
    }

    private fun requireValidNumbers(details: RecipeDetails) {
        if (listOfNotNull(details.servings, details.prepMinutes, details.cookMinutes)
                .any { it < 0 }
        ) {
            throw DataError.Invalid("Times and servings cannot be negative.")
        }
    }

    private suspend fun blockEditDiffers(
        block: BlockEntity,
        text: String,
        edit: BlockEdit,
    ): Boolean {
        if (text != block.text || edit.optional != block.optional) return true
        if (block.section == Section.Ingredient) {
            return edit.quantity.trimUnicode() != block.quantity || edit.unit.trimUnicode() != block.unit
        }
        return blockDao.stepUses(block.id) != normalizeLines(edit.stepIngredients)
    }

    private suspend fun saveBlockEdit(
        recipeId: String,
        block: BlockEntity,
        text: String,
        edit: BlockEdit,
    ) {
        ensureHistory(recipeId)
        val ingredient = block.section == Section.Ingredient
        blockDao.updateFields(
            blockId = block.id,
            text = text,
            quantity = if (ingredient) edit.quantity.trimUnicode() else "",
            unit = if (ingredient) edit.unit.trimUnicode() else "",
            optional = edit.optional,
        )
        if (block.section == Section.Step) replaceStepUses(block.id, edit.stepIngredients)
        finishBlockChange(recipeId, blockLabel(block.section, "edited"))
    }

    /** The part every block change shares: drop the chart, stamp, record. */
    private suspend fun finishBlockChange(recipeId: String, label: String) {
        recipeDao.invalidateChart(recipeId)
        recipeDao.touch(recipeId, stamp())
        recordVersion(recipeId, label)
    }

    /** Rewrites a section's positions as 0..n-1, safe against the unique position index. */
    private suspend fun renumberSection(recipeId: String, section: Section) {
        val ordered = blockDao.blocks(recipeId)
            .filter { it.section == section }
            .sortedBy { it.position }
        blockDao.parkSection(recipeId, section)
        ordered.forEachIndexed { index, block ->
            blockDao.setPosition(block.id, index.toLong())
        }
    }

    private suspend fun insertBlocks(
        recipeId: String,
        ingredients: List<SnapshotIngredient>,
        steps: List<SnapshotStep>,
    ) {
        ingredients.forEachIndexed { position, ingredient ->
            blockDao.insert(
                BlockEntity(
                    id = newId(),
                    recipeId = recipeId,
                    section = Section.Ingredient,
                    position = position.toLong(),
                    text = ingredient.name,
                    quantity = ingredient.quantity,
                    unit = ingredient.unit,
                    optional = ingredient.optional,
                ),
            )
        }
        steps.forEachIndexed { position, step ->
            val stepId = newId()
            blockDao.insert(
                BlockEntity(
                    id = stepId,
                    recipeId = recipeId,
                    section = Section.Step,
                    position = position.toLong(),
                    text = step.text,
                    quantity = "",
                    unit = "",
                    optional = false,
                ),
            )
            replaceStepUses(stepId, step.ingredients)
        }
    }

    private fun normalizeLines(lines: List<String>): List<String> =
        lines.asSequence()
            .flatMap { it.split('\n').asSequence() }
            .map { it.trimUnicode() }
            .filter { it.isNotEmpty() }
            .toList()

    private fun blockLabel(section: Section, action: String): String {
        val noun = if (section == Section.Step) "Step" else "Ingredient"
        return "$noun $action"
    }

    private fun RecipeWithContent.toDetail(): RecipeDetail {
        val ordered = blocks.sortedWith(compareBy({ it.block.section }, { it.block.position }))
        return RecipeDetail(
            id = recipe.id,
            title = recipe.title,
            description = recipe.description,
            servings = recipe.servings,
            servingChoices = parseServingChoices(recipe.servingChoicesJson),
            prepMinutes = recipe.prepMinutes,
            cookMinutes = recipe.cookMinutes,
            chartJson = recipe.chartJson,
            plateName = recipe.plateName,
            folder = recipe.folder,
            cuisine = recipe.cuisine,
            thumbnailPath = recipe.thumbnailPath,
            createdAt = recipe.createdAt,
            updatedAt = recipe.updatedAt,
            ingredients = ordered
                .filter { it.block.section == Section.Ingredient }
                .map { it.toBlock() },
            steps = ordered
                .filter { it.block.section == Section.Step }
                .map {
                    Step(
                        id = it.block.id,
                        position = it.block.position,
                        text = it.block.text,
                        ingredients = it.stepIngredients.sortedBy { use -> use.position }
                            .map { use -> use.text },
                    )
                },
            sources = sources.sortedBy { it.position }.map { Source(it.title, it.url) },
        )
    }

    private fun RecipeWithBlocks.toCard(): LibraryCard = LibraryCard(
        id = recipe.id,
        title = recipe.title,
        description = recipe.description,
        servings = recipe.servings,
        prepMinutes = recipe.prepMinutes,
        cookMinutes = recipe.cookMinutes,
        thumbnailPath = recipe.thumbnailPath,
        folder = recipe.folder,
        cuisine = recipe.cuisine,
        createdAt = recipe.createdAt,
        updatedAt = recipe.updatedAt,
        ingredients = blocks
            .filter { it.section == Section.Ingredient }
            .sortedBy { it.position }
            .map { it.toBlock() },
    )

    private fun BlockEntity.toBlock(): Block =
        Block(id, section, position, text, quantity, unit, optional)

    private fun BlockWithIngredients.toBlock(): Block = block.toBlock()

    private fun VersionSummaryRow.toSummary(): VersionSummary =
        VersionSummary(version, label, createdAt)

    private fun VersionDetailRow.toDetail(): VersionDetail {
        val decoded = runCatching { AppJson.decodeFromString<RecipeSnapshot>(this.snapshot) }
            .getOrElse { throw DataError.Invalid("Stored recipe version is invalid: ${it.message}") }
        if (decoded.schemaVersion != 1) {
            throw DataError.Invalid(
                "Stored recipe version uses unsupported schema ${decoded.schemaVersion}.",
            )
        }
        return VersionDetail(version, label, createdAt, decoded)
    }

    private class StoredCandidate(val index: Int, val seconds: Long, val path: String)
}
