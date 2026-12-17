package com.reciperepository.app.sync

import androidx.room.withTransaction
import com.reciperepository.app.data.db.AppDatabase
import com.reciperepository.app.data.db.BlockEntity
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatMessageEntity
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.db.StepIngredientEntity
import com.reciperepository.app.data.db.SyncDocEntity
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.domain.AppJson
import com.reciperepository.app.domain.Section
import com.reciperepository.app.domain.Source
import com.reciperepository.app.domain.newId
import com.reciperepository.app.domain.parseServingChoices
import com.reciperepository.app.domain.encodeServingChoices
import com.reciperepository.app.domain.sync.ChatDoc
import com.reciperepository.app.domain.sync.NoteDoc
import com.reciperepository.app.domain.sync.RecipeDoc
import com.reciperepository.app.domain.sync.RecipeDocIngredient
import com.reciperepository.app.domain.sync.RecipeDocStep
import com.reciperepository.app.domain.sync.SyncJson
import com.reciperepository.app.domain.sync.SyncKind
import com.reciperepository.app.domain.sync.VersionDoc
import com.reciperepository.app.domain.sync.checkedChat
import com.reciperepository.app.domain.sync.checkedNote
import com.reciperepository.app.domain.sync.checkedRecipe
import com.reciperepository.app.domain.sync.checkedVersion
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** A built document ready for push, with the photo bytes its blob ids refer to. */
data class BuiltDoc(
    val docId: String,
    val kind: SyncKind,
    val recipeId: String,
    val seq: Long,
    val deleted: Boolean,
    val body: JsonObject?,
    val blobs: List<String>,
    val blobBytes: Map<String, ByteArray>,
)

/** Built or applied validated bodies. */
sealed interface ValidatedBody {
    data class Recipe(val doc: RecipeDoc) : ValidatedBody
    data class Version(val doc: VersionDoc) : ValidatedBody
    data class Note(val doc: NoteDoc) : ValidatedBody
    data class Chat(val doc: ChatDoc) : ValidatedBody
}

/**
 * Maps sync documents to and from the existing Room entities and image files.
 * Apply methods run inside the caller's `withTransaction`; triggers record the
 * change, and SyncEngine records the resulting local seq as applied_seq.
 */
class DocumentStore(
    private val db: AppDatabase,
    private val images: ImageStore,
) {
    private val syncDao = db.syncDao()
    private val recipeDao = db.recipeDao()
    private val blockDao = db.blockDao()
    private val sourceDao = db.sourceDao()
    private val noteDao = db.noteDao()
    private val chatDao = db.chatDao()
    private val recipeThumbnailDao = db.thumbnailDao()

    private fun obj(element: JsonElement): JsonObject = element as JsonObject

    suspend fun build(
        row: SyncDocEntity,
        hub: HubKind,
        libraryKey: ByteArray?,
    ): BuiltDoc? {
        val kind = SyncKind.parse(row.kind) ?: return null
        if (row.deleted) {
            return BuiltDoc(row.docId, kind, row.recipeId, row.seq, deleted = true, body = null, blobs = emptyList(), blobBytes = emptyMap())
        }
        return when (kind) {
            SyncKind.Recipe -> buildRecipe(row, hub, libraryKey)
            SyncKind.Version -> buildVersion(row)
            SyncKind.Note -> buildNote(row, hub, libraryKey)
            SyncKind.Chat -> buildChat(row)
        }
    }

    private suspend fun buildRecipe(row: SyncDocEntity, hub: HubKind, libraryKey: ByteArray?): BuiltDoc? {
        val recipe = syncDao.recipe(row.docId)
            ?: return BuiltDoc(row.docId, SyncKind.Recipe, row.recipeId, row.seq, true, null, emptyList(), emptyMap())
        val blocks = blockDao.blocks(row.docId)
        val stepUses = blockDao.stepUsesForRecipe(row.docId).groupBy({ it.stepId }, { it.text })
        val ingredients = blocks
            .filter { it.section == Section.Ingredient }
            .sortedBy { it.position }
            .map { RecipeDocIngredient(it.id, it.text, it.quantity, it.unit, it.optional) }
        val steps = blocks
            .filter { it.section == Section.Step }
            .sortedBy { it.position }
            .map { RecipeDocStep(it.id, it.text, stepUses[it.id].orEmpty()) }
        val sources = sourceDao.forRecipe(row.docId)
            .sortedBy { it.position }
            .map { Source(it.title, it.url) }
        val photoBytes = recipe.thumbnailPath?.let { images.read(it) }
        val photoId = photoBytes?.let { SyncCrypto.blobId(hub, libraryKey, it) }
        val body = RecipeDoc(
            title = recipe.title,
            plateName = recipe.plateName,
            description = recipe.description,
            servings = recipe.servings,
            servingChoices = parseServingChoices(recipe.servingChoicesJson),
            prepMinutes = recipe.prepMinutes,
            cookMinutes = recipe.cookMinutes,
            folder = recipe.folder,
            cuisine = recipe.cuisine,
            ingredients = ingredients,
            steps = steps,
            sources = sources,
            chartJson = recipe.chartJson,
            photo = photoId,
            createdAt = recipe.createdAt,
            updatedAt = recipe.updatedAt,
        )
        val json = SyncJson.encodeToJsonElement(RecipeDoc.serializer(), body) as JsonObject
        val blobs = listOfNotNull(photoId)
        val blobBytes = photoBytes?.let { bytes -> photoId?.let { id -> mapOf(id to bytes) } }.orEmpty()
        return BuiltDoc(row.docId, SyncKind.Recipe, row.recipeId, row.seq, false, json, blobs, blobBytes)
    }

    private suspend fun buildVersion(row: SyncDocEntity): BuiltDoc? {
        val version = syncDao.version(row.docId)
            ?: return BuiltDoc(row.docId, SyncKind.Version, row.recipeId, row.seq, true, null, emptyList(), emptyMap())
        val snapshot = runCatching { Json.parseToJsonElement(version.snapshot) }.getOrElse { JsonObject(emptyMap()) }
        val body = VersionDoc(
            recipeId = version.recipeId,
            number = version.version,
            label = version.label,
            snapshot = snapshot,
            createdAt = version.createdAt,
        )
        val json = SyncJson.encodeToJsonElement(VersionDoc.serializer(), body) as JsonObject
        return BuiltDoc(row.docId, SyncKind.Version, row.recipeId, row.seq, false, json, emptyList(), emptyMap())
    }

    private suspend fun buildNote(row: SyncDocEntity, hub: HubKind, libraryKey: ByteArray?): BuiltDoc? {
        val note = syncDao.note(row.docId)
            ?: return BuiltDoc(row.docId, SyncKind.Note, row.recipeId, row.seq, true, null, emptyList(), emptyMap())
        val photoBytes = note.photoPath?.let { images.read(it) }
        val photoId = photoBytes?.let { SyncCrypto.blobId(hub, libraryKey, it) }
        val body = NoteDoc(
            recipeId = note.recipeId,
            version = note.version,
            body = note.body,
            photo = photoId,
            chatMessageId = note.chatMessageId,
            createdAt = note.createdAt,
            updatedAt = note.updatedAt,
        )
        val json = SyncJson.encodeToJsonElement(NoteDoc.serializer(), body) as JsonObject
        val blobs = listOfNotNull(photoId)
        val blobBytes = photoBytes?.let { bytes -> photoId?.let { id -> mapOf(id to bytes) } }.orEmpty()
        return BuiltDoc(row.docId, SyncKind.Note, row.recipeId, row.seq, false, json, blobs, blobBytes)
    }

    private suspend fun buildChat(row: SyncDocEntity): BuiltDoc? {
        val chat = syncDao.chat(row.docId)
            ?: return BuiltDoc(row.docId, SyncKind.Chat, row.recipeId, row.seq, true, null, emptyList(), emptyMap())
        if (chat.status == ChatStatus.Pending || chat.changeState == ChangeState.Drafting) return null
        val proposal = if (chat.proposalJson.isEmpty()) {
            null
        } else {
            runCatching { Json.parseToJsonElement(chat.proposalJson) }.getOrNull()
        }
        val sources = if (chat.sourcesJson.isEmpty()) {
            emptyList()
        } else {
            runCatching { AppJson.decodeFromString<List<Source>>(chat.sourcesJson) }.getOrDefault(emptyList())
        }
        val body = ChatDoc(
            recipeId = chat.recipeId,
            role = chat.role.db,
            content = chat.content,
            status = chat.status.db,
            changeLabel = chat.changeLabel,
            changeState = chat.changeState.db,
            proposal = proposal,
            proposalBase = chat.proposalBase,
            sources = sources,
            createdAt = chat.createdAt,
        )
        val json = SyncJson.encodeToJsonElement(ChatDoc.serializer(), body) as JsonObject
        return BuiltDoc(row.docId, SyncKind.Chat, row.recipeId, row.seq, false, json, emptyList(), emptyMap())
    }

    // ---- validation and apply ----

    fun validate(kind: SyncKind, doc: WireDoc): ValidatedBody = when (kind) {
        SyncKind.Recipe -> ValidatedBody.Recipe(checkedRecipe(SyncJson.decodeFromJsonElement(RecipeDoc.serializer(), doc.body ?: throw IllegalArgumentException("recipe has no body"))))
        SyncKind.Version -> ValidatedBody.Version(checkedVersion(SyncJson.decodeFromJsonElement(VersionDoc.serializer(), doc.body ?: throw IllegalArgumentException("version has no body"))))
        SyncKind.Note -> ValidatedBody.Note(checkedNote(SyncJson.decodeFromJsonElement(NoteDoc.serializer(), doc.body ?: throw IllegalArgumentException("note has no body"))))
        SyncKind.Chat -> ValidatedBody.Chat(checkedChat(SyncJson.decodeFromJsonElement(ChatDoc.serializer(), doc.body ?: throw IllegalArgumentException("chat has no body"))))
    }

    suspend fun apply(id: String, body: ValidatedBody, photoPath: String?) {
        when (body) {
            is ValidatedBody.Recipe -> applyRecipe(id, body.doc, photoPath)
            is ValidatedBody.Version -> applyVersion(id, body.doc)
            is ValidatedBody.Note -> applyNote(id, body.doc, photoPath)
            is ValidatedBody.Chat -> applyChat(id, body.doc)
        }
    }

    suspend fun delete(kind: SyncKind, id: String) {
        when (kind) {
            SyncKind.Recipe -> {
                recipeThumbnailDao.deleteForRecipe(id)
                recipeDao.delete(id)
            }
            SyncKind.Version -> syncDao.deleteVersionById(id)
            SyncKind.Note -> syncDao.deleteNoteById(id)
            SyncKind.Chat -> syncDao.deleteChatById(id)
        }
    }

    /** Photo file names a recipe deletion or a local wipe should remove after commit. */
    suspend fun recipePhotoPaths(id: String): List<String> {
        val recipe = syncDao.recipe(id)
        val notes = noteDao.photoPaths(id)
        val candidates = recipeThumbnailDao.forRecipe(id).map { it.imagePath }
        return listOfNotNull(recipe?.thumbnailPath) + notes + candidates
    }

    suspend fun notePhotoPath(id: String): String? = syncDao.note(id)?.photoPath

    suspend fun existingRecipePhoto(id: String): String? = syncDao.recipe(id)?.thumbnailPath

    suspend fun existingNotePhoto(id: String): String? = syncDao.note(id)?.photoPath

    private suspend fun applyRecipe(id: String, doc: RecipeDoc, photoPath: String?) {
        val choicesJson = encodeServingChoices(doc.servingChoices)
        syncDao.insertRecipeIgnore(
            id = id,
            title = doc.title,
            description = doc.description,
            servings = doc.servings,
            prepMinutes = doc.prepMinutes,
            cookMinutes = doc.cookMinutes,
            createdAt = doc.createdAt,
            updatedAt = doc.updatedAt,
            chartJson = doc.chartJson,
            plateName = doc.plateName,
            folder = doc.folder,
            cuisine = doc.cuisine,
            thumbnailPath = photoPath,
            servingChoicesJson = choicesJson,
        )
        syncDao.updateRecipeSync(
            id = id,
            title = doc.title,
            description = doc.description,
            servings = doc.servings,
            prepMinutes = doc.prepMinutes,
            cookMinutes = doc.cookMinutes,
            createdAt = doc.createdAt,
            updatedAt = doc.updatedAt,
            chartJson = doc.chartJson,
            plateName = doc.plateName,
            folder = doc.folder,
            cuisine = doc.cuisine,
            thumbnailPath = photoPath,
            servingChoicesJson = choicesJson,
        )
        blockDao.deleteForRecipe(id)
        doc.ingredients.forEachIndexed { index, item ->
            blockDao.insert(
                BlockEntity(
                    id = item.id,
                    recipeId = id,
                    section = Section.Ingredient,
                    position = index.toLong(),
                    text = item.name,
                    quantity = item.quantity,
                    unit = item.unit,
                    optional = item.optional,
                ),
            )
        }
        doc.steps.forEachIndexed { index, step ->
            blockDao.insert(
                BlockEntity(
                    id = step.id,
                    recipeId = id,
                    section = Section.Step,
                    position = index.toLong(),
                    text = step.text,
                    quantity = "",
                    unit = "",
                    optional = false,
                ),
            )
            if (step.ingredients.isNotEmpty()) {
                blockDao.insertStepUses(
                    step.ingredients.mapIndexed { position, text ->
                        StepIngredientEntity(newId(), step.id, position.toLong(), text)
                    },
                )
            }
        }
        syncDao.deleteSourcesForRecipe(id)
        doc.sources.forEachIndexed { position, source ->
            sourceDao.insert(com.reciperepository.app.data.db.SourceEntity(newId(), id, position.toLong(), source.title, source.url))
        }
    }

    private suspend fun applyVersion(id: String, doc: VersionDoc) {
        val snapshot = doc.snapshot.toString()
        syncDao.insertVersionIgnore(id, doc.recipeId, doc.number, doc.label, snapshot, doc.createdAt)
        syncDao.updateVersionSync(id, doc.recipeId, doc.number, doc.label, snapshot, doc.createdAt)
        syncDao.raiseVersionCounter(doc.recipeId, doc.number)
    }

    private suspend fun applyNote(id: String, doc: NoteDoc, photoPath: String?) {
        val chatId = doc.chatMessageId?.takeIf { syncDao.chatExists(it) }
        syncDao.insertNoteIgnore(
            id = id,
            recipeId = doc.recipeId,
            version = doc.version,
            body = doc.body,
            photoPath = photoPath,
            chatMessageId = chatId,
            createdAt = doc.createdAt,
            updatedAt = doc.updatedAt,
        )
        syncDao.updateNoteSync(
            id = id,
            recipeId = doc.recipeId,
            version = doc.version,
            body = doc.body,
            photoPath = photoPath,
            chatMessageId = chatId,
            createdAt = doc.createdAt,
            updatedAt = doc.updatedAt,
        )
    }

    private suspend fun applyChat(id: String, doc: ChatDoc) {
        val proposalJson = doc.proposal?.let { SyncJson.encodeToString(JsonElement.serializer(), it) } ?: ""
        val sourcesJson = if (doc.sources.isEmpty()) "" else AppJson.encodeToString(doc.sources)
        syncDao.insertChatIgnore(
            id = id,
            recipeId = doc.recipeId,
            role = doc.role,
            content = doc.content,
            status = doc.status,
            changeLabel = doc.changeLabel,
            changeState = doc.changeState,
            proposalJson = proposalJson,
            proposalBase = doc.proposalBase,
            sourcesJson = sourcesJson,
            createdAt = doc.createdAt,
        )
        syncDao.updateChatSync(
            id = id,
            recipeId = doc.recipeId,
            role = doc.role,
            content = doc.content,
            status = doc.status,
            changeLabel = doc.changeLabel,
            changeState = doc.changeState,
            proposalJson = proposalJson,
            proposalBase = doc.proposalBase,
            sourcesJson = sourcesJson,
            createdAt = doc.createdAt,
        )
    }

    // ---- photos ----

    /** Reuses [existingPath] when its bytes already hash to [blobId], else downloads and stores it. */
    suspend fun localPhotoPath(
        client: SyncClient,
        hub: HubKind,
        libraryKey: ByteArray?,
        existingPath: String?,
        blobId: String,
    ): String? {
        if (existingPath != null) {
            val bytes = images.read(existingPath)
            if (bytes != null && SyncCrypto.blobId(hub, libraryKey, bytes) == blobId) return existingPath
        }
        val bytes = client.getBlob(blobId) ?: return null
        return images.store(bytes)
    }

    // ---- local wipe (stops 2 and 3) ----

    suspend fun wipeLibrary() {
        db.withTransaction {
            syncDao.deleteAllThumbnailCandidates()
            syncDao.deleteAllDraftThumbnails()
            syncDao.deleteAllDrafts()
            syncDao.deleteAllRecipes()
            syncDao.clearDocs()
            syncDao.resetCounter()
        }
        images.deleteAll()
    }

    /** Tombstone helpers used by the version clash plan. */
    suspend fun renumberLocalVersion(id: String, number: Long) {
        val version = syncDao.version(id) ?: return
        syncDao.updateVersionSync(id, version.recipeId, number, version.label, version.snapshot, version.createdAt)
        syncDao.raiseVersionCounter(version.recipeId, number)
    }

    suspend fun moveNoteVersion(id: String, version: Long, updatedAt: String) {
        val note = syncDao.note(id) ?: return
        syncDao.updateNoteVersion(id, version, updatedAt)
    }

    suspend fun versionByNumber(recipeId: String, number: Long) = syncDao.versionByNumber(recipeId, number)

    suspend fun maxVersionFor(recipeId: String): Long =
        maxOf(syncDao.maxVersion(recipeId) ?: 0, syncDao.counterFor(recipeId) ?: 0)

    suspend fun versionsForRecipe(recipeId: String) = syncDao.versionsForRecipe(recipeId)

    suspend fun localNotesForRecipe(recipeId: String) = noteDao.forRecipe(recipeId)

    suspend fun insertVersionRow(
        id: String,
        recipeId: String,
        number: Long,
        label: String,
        snapshot: JsonElement,
        createdAt: String,
    ) {
        val text = snapshot.toString()
        syncDao.insertVersionIgnore(id, recipeId, number, label, text, createdAt)
        syncDao.updateVersionSync(id, recipeId, number, label, text, createdAt)
        syncDao.raiseVersionCounter(recipeId, number)
    }

    suspend fun recipeExists(id: String): Boolean = syncDao.recipe(id) != null

    suspend fun chatExists(id: String): Boolean = syncDao.chatExists(id)

    @Suppress("unused")
    private fun unusedJsonPrimitive(value: String) = JsonPrimitive(value)
}
