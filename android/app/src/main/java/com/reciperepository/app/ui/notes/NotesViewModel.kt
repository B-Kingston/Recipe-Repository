package com.reciperepository.app.ui.notes

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reciperepository.app.data.repo.DataError
import com.reciperepository.app.data.repo.ImageStore
import com.reciperepository.app.data.repo.Note
import com.reciperepository.app.data.repo.NoteRepository
import com.reciperepository.app.data.repo.RecipeRepository
import com.reciperepository.app.data.repo.VersionSummary
import com.reciperepository.app.domain.AppError
import com.reciperepository.app.domain.GENERIC_FAILURE
import com.reciperepository.app.media.image.normalizedPhotoJpeg
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the notes screen shows. */
sealed interface NotesUiState {
    data object Loading : NotesUiState
    data class Failed(val message: String) : NotesUiState

    data class Content(
        /** Newest first, as the server lists them. */
        val notes: List<NoteRow>,
        val versions: List<VersionSummary>,
        /** The add form (a null [NoteDraft.noteId]) or the note being edited inline. */
        val draft: NoteDraft? = null,
        val pendingDelete: NoteRow? = null,
        val viewingPhoto: File? = null,
        val busy: Boolean = false,
        val notice: NotesNotice? = null,
    ) : NotesUiState
}

/** One note as the list reads it; the screen words [version] as "Whole recipe" or a version. */
data class NoteRow(
    val id: String,
    val body: String,
    val time: String,
    val version: Long?,
    val photo: File?,
    val fromChat: Boolean,
)

/** A note being written: [noteId] null adds, otherwise it edits that note in place. */
data class NoteDraft(
    val noteId: String? = null,
    val body: String = "",
    val about: Long? = null,
    /** A picked, already normalised JPEG; edit forms keep the stored photo instead. */
    val photo: ByteArray? = null,
)

/** A confirmation the screen words itself; [Error] carries a data-layer message. */
sealed interface NotesNotice {
    data object Added : NotesNotice
    data object Saved : NotesNotice
    data object Deleted : NotesNotice
    data class Error(val text: String) : NotesNotice
}

/**
 * The cook's notes on one recipe. Text and photo rules live in [NoteRepository];
 * this holds the add/edit form and the photo picker's normalised JPEG.
 */
class NotesViewModel(
    private val recipeId: String,
    private val notes: NoteRepository,
    private val recipes: RecipeRepository,
    private val images: ImageStore,
    private val resolver: ContentResolver,
) : ViewModel() {

    private val _state = MutableStateFlow<NotesUiState>(NotesUiState.Loading)
    val state: StateFlow<NotesUiState> = _state.asStateFlow()

    init {
        observe()
    }

    fun retry() {
        if (_state.value is NotesUiState.Loading) return
        _state.value = NotesUiState.Loading
        observe()
    }

    fun startAdd() {
        val content = contentOrNull() ?: return
        if (content.busy || content.draft != null) return
        updateContent { it.copy(draft = NoteDraft()) }
    }

    fun startEdit(noteId: String) {
        val content = contentOrNull() ?: return
        if (content.busy || content.draft != null) return
        val note = content.notes.firstOrNull { it.id == noteId } ?: return
        updateContent { it.copy(draft = NoteDraft(note.id, note.body, note.version)) }
    }

    fun updateDraft(draft: NoteDraft) = updateContent { content ->
        if (content.draft == null) content else content.copy(draft = draft)
    }

    fun cancelDraft() = updateContent { it.copy(draft = null) }

    fun choosePhoto(uri: Uri) {
        val draft = contentOrNull()?.draft ?: return
        if (draft.noteId != null) return
        launchWrite {
            val jpeg = normalizedPhotoJpeg(resolver, uri)
            updateContent { current ->
                val open = current.draft
                if (open == null || open.noteId != null) current
                else current.copy(draft = open.copy(photo = jpeg))
            }
        }
    }

    fun removePhoto() = updateContent { content ->
        content.draft?.let { content.copy(draft = it.copy(photo = null)) } ?: content
    }

    fun saveDraft() {
        val content = contentOrNull() ?: return
        if (content.busy) return
        val draft = content.draft ?: return
        updateContent { it.copy(busy = true, notice = null) }
        launchWrite {
            val noteId = draft.noteId
            if (noteId == null) {
                notes.insertNote(recipeId, draft.about, draft.body, photo = draft.photo)
                updateContent {
                    it.copy(busy = false, draft = null, notice = NotesNotice.Added)
                }
            } else {
                notes.updateNote(recipeId, noteId, draft.body, draft.about)
                updateContent {
                    it.copy(busy = false, draft = null, notice = NotesNotice.Saved)
                }
            }
        }
    }

    fun requestDelete(noteId: String) {
        val content = contentOrNull() ?: return
        if (content.busy) return
        val note = content.notes.firstOrNull { it.id == noteId } ?: return
        updateContent { it.copy(pendingDelete = note) }
    }

    fun dismissDelete() = updateContent { it.copy(pendingDelete = null) }

    fun confirmDelete() {
        val content = contentOrNull() ?: return
        val note = content.pendingDelete ?: return
        if (content.busy) return
        updateContent { it.copy(busy = true, notice = null) }
        launchWrite {
            notes.deleteNote(recipeId, note.id)
            updateContent {
                it.copy(
                    busy = false,
                    pendingDelete = null,
                    draft = if (it.draft?.noteId == note.id) null else it.draft,
                    notice = NotesNotice.Deleted,
                )
            }
        }
    }

    fun viewPhoto(noteId: String) {
        val note = contentOrNull()?.notes?.firstOrNull { it.id == noteId } ?: return
        val photo = note.photo ?: return
        updateContent { it.copy(viewingPhoto = photo) }
    }

    fun dismissPhoto() = updateContent { it.copy(viewingPhoto = null) }

    fun noticeShown() = updateContent { it.copy(notice = null) }

    private fun observe() {
        viewModelScope.launch {
            try {
                recipes.recipe(recipeId)
            } catch (error: Throwable) {
                _state.value = NotesUiState.Failed(error.displayMessage())
                return@launch
            }
            combine(
                notes.observeNotes(recipeId),
                recipes.observeVersions(recipeId),
            ) { list, versions -> list to versions }
                .catch { error -> _state.value = NotesUiState.Failed(error.displayMessage()) }
                .collect { (list, versions) ->
                    val rows = list.map { it.toRow() }
                    val current = _state.value as? NotesUiState.Content
                    _state.value = current?.copy(notes = rows, versions = versions)
                        ?: NotesUiState.Content(
                            notes = rows,
                            versions = versions,
                            draft = if (rows.isEmpty()) NoteDraft() else null,
                        )
                }
        }
    }

    private fun launchWrite(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                fail(error)
            }
        }
    }

    private fun fail(error: Throwable) {
        updateContent {
            it.copy(busy = false, notice = NotesNotice.Error(error.displayMessage()))
        }
    }

    private fun updateContent(transform: (NotesUiState.Content) -> NotesUiState.Content) {
        _state.update { current ->
            if (current is NotesUiState.Content) transform(current) else current
        }
    }

    private fun contentOrNull(): NotesUiState.Content? = _state.value as? NotesUiState.Content

    private fun Note.toRow(): NoteRow = NoteRow(
        id = id,
        body = body,
        time = time,
        version = version,
        photo = photoPath?.let { images.file(it) },
        fromChat = chatMessageId != null,
    )
}

private fun Throwable.displayMessage(): String = when (this) {
    is AppError -> userMessage
    is DataError -> message ?: GENERIC_FAILURE
    else -> GENERIC_FAILURE
}
