package com.reciperepository.app.ui.notes

import android.content.res.Configuration
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.reciperepository.app.R
import com.reciperepository.app.data.repo.VersionSummary
import com.reciperepository.app.ui.appViewModel
import com.reciperepository.app.ui.components.AppTopBar
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.EmptyState
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.theme.RecipeTheme
import java.io.File

/** The actions the stateless notes screen offers. */
class NotesActions(
    val onBack: () -> Unit,
    val onRetry: () -> Unit,
    val onAdd: () -> Unit,
    val onEdit: (noteId: String) -> Unit,
    val onDraftChange: (NoteDraft) -> Unit,
    val onChoosePhoto: () -> Unit,
    val onRemovePhoto: () -> Unit,
    val onSaveDraft: () -> Unit,
    val onCancelDraft: () -> Unit,
    val onDelete: (noteId: String) -> Unit,
    val onConfirmDelete: () -> Unit,
    val onDismissDelete: () -> Unit,
    val onViewPhoto: (noteId: String) -> Unit,
    val onDismissPhoto: () -> Unit,
    val onNoticeShown: () -> Unit,
)

/** Nav entry for one recipe's notes. */
@Composable
fun NotesScreen(recipeId: String, onBack: () -> Unit) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val viewModel = appViewModel { container, _ ->
        NotesViewModel(recipeId, container.notes, container.recipes, container.images, resolver)
    }
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.choosePhoto(uri)
    }
    NotesScreenHost(viewModel, onBack) {
        pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
}

@Composable
internal fun NotesScreenHost(
    viewModel: NotesViewModel,
    onBack: () -> Unit,
    onChoosePhoto: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    NotesScreen(
        state = state,
        actions = NotesActions(
            onBack = onBack,
            onRetry = viewModel::retry,
            onAdd = viewModel::startAdd,
            onEdit = viewModel::startEdit,
            onDraftChange = viewModel::updateDraft,
            onChoosePhoto = onChoosePhoto,
            onRemovePhoto = viewModel::removePhoto,
            onSaveDraft = viewModel::saveDraft,
            onCancelDraft = viewModel::cancelDraft,
            onDelete = viewModel::requestDelete,
            onConfirmDelete = viewModel::confirmDelete,
            onDismissDelete = viewModel::dismissDelete,
            onViewPhoto = viewModel::viewPhoto,
            onDismissPhoto = viewModel::dismissPhoto,
            onNoticeShown = viewModel::noticeShown,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NotesScreen(
    state: NotesUiState,
    actions: NotesActions,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbars = remember { SnackbarHostState() }
    val notice = (state as? NotesUiState.Content)?.notice
    val noticeText = notice?.let { notesNoticeText(it) }
    LaunchedEffect(noticeText) {
        if (noticeText != null) {
            snackbars.showSnackbar(noticeText)
            actions.onNoticeShown()
        }
    }
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.notes_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.notes_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = screenPadding(), vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (state) {
                    NotesUiState.Loading -> LoadingState()
                    is NotesUiState.Failed -> ErrorState(state.message, onRetry = actions.onRetry)
                    is NotesUiState.Content -> NotesContent(state, actions)
                }
            }
        }
    }
    content(state)?.pendingDelete?.let { note ->
        ConfirmDialog(
            title = stringResource(
                if (note.photo != null) R.string.notes_delete_with_photo_title else R.string.notes_delete_title,
            ),
            message = stringResource(R.string.notes_delete_message),
            confirmLabel = stringResource(R.string.notes_delete_note),
            onConfirm = actions.onConfirmDelete,
            onDismissRequest = actions.onDismissDelete,
            destructive = true,
        )
    }
    content(state)?.viewingPhoto?.let { photo ->
        PhotoViewer(photo = photo, onDismiss = actions.onDismissPhoto)
    }
}

@Composable
private fun NotesContent(state: NotesUiState.Content, actions: NotesActions) {
    Text(
        text = stringResource(R.string.notes_intro),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.notes.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.notes_empty_title),
            message = stringResource(R.string.notes_empty_message),
        )
    }
    state.notes.forEach { note ->
        if (state.draft?.noteId == note.id) {
            NoteForm(
                draft = state.draft,
                versions = state.versions,
                busy = state.busy,
                isNew = false,
                actions = actions,
            )
        } else {
            NoteCard(
                note = note,
                versions = state.versions,
                enabled = state.draft == null && !state.busy,
                actions = actions,
            )
        }
    }
    val draft = state.draft
    when {
        draft == null -> OutlinedButton(
            onClick = actions.onAdd,
            enabled = !state.busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text(
                text = stringResource(R.string.notes_add),
                modifier = Modifier.padding(start = 8.dp),
            )
        }

        draft.noteId == null -> NoteForm(
            draft = draft,
            versions = state.versions,
            busy = state.busy,
            isNew = true,
            actions = actions,
        )
    }
}

@Composable
private fun NoteCard(
    note: NoteRow,
    versions: List<VersionSummary>,
    enabled: Boolean,
    actions: NotesActions,
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = noteMeta(note, versions),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (note.body.isNotEmpty()) {
                Text(text = note.body, style = MaterialTheme.typography.bodyLarge)
            }
            note.photo?.let { photo ->
                AsyncImage(
                    model = photo,
                    contentDescription = stringResource(R.string.notes_photo_description, note.time),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable { actions.onViewPhoto(note.id) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { actions.onEdit(note.id) }, enabled = enabled) {
                    Text(stringResource(R.string.notes_edit))
                }
                TextButton(
                    onClick = { actions.onDelete(note.id) },
                    enabled = enabled,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(stringResource(R.string.notes_delete))
                }
            }
        }
    }
}

@Composable
private fun noteMeta(note: NoteRow, versions: List<VersionSummary>): String {
    val parts = listOf(note.time, aboutText(versions, note.version))
    val fromChat = if (note.fromChat) listOf(stringResource(R.string.notes_from_chat)) else emptyList()
    return (parts + fromChat).joinToString(" · ")
}

@Composable
private fun PhotoViewer(photo: File, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
                AsyncImage(
                    model = photo,
                    contentDescription = stringResource(R.string.notes_photo_viewer_description),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.notes_close_photo),
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
private fun notesNoticeText(notice: NotesNotice): String = when (notice) {
    NotesNotice.Added -> stringResource(R.string.notes_added)
    NotesNotice.Saved -> stringResource(R.string.notes_saved)
    NotesNotice.Deleted -> stringResource(R.string.notes_deleted)
    is NotesNotice.Error -> notice.text
}

private fun content(state: NotesUiState): NotesUiState.Content? =
    state as? NotesUiState.Content

@Composable
private fun screenPadding(): Dp =
    if (LocalConfiguration.current.screenWidthDp >= 600) 24.dp else 16.dp

private fun previewActions() = NotesActions(
    onBack = {},
    onRetry = {},
    onAdd = {},
    onEdit = {},
    onDraftChange = {},
    onChoosePhoto = {},
    onRemovePhoto = {},
    onSaveDraft = {},
    onCancelDraft = {},
    onDelete = {},
    onConfirmDelete = {},
    onDismissDelete = {},
    onViewPhoto = {},
    onDismissPhoto = {},
    onNoticeShown = {},
)

private fun previewVersions() = listOf(
    VersionSummary(
        version = 1,
        label = "Recipe created with AI",
        createdAt = "2026-10-15T09:05:00Z",
    ),
)

private fun previewNotes() = listOf(
    NoteRow(
        id = "note-1",
        body = "Too salty with a whole stock cube. Use half next time.",
        time = "15 Oct 2026, 22:11",
        version = null,
        photo = null,
        fromChat = false,
    ),
    NoteRow(
        id = "note-2",
        body = "Less salt, more acid.",
        time = "14 Oct 2026, 19:02",
        version = 1,
        photo = null,
        fromChat = true,
    ),
)

@Preview(name = "Notes content light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Notes content dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun NotesContentPreview() {
    RecipeTheme(dynamicColor = false) {
        NotesScreen(
            state = NotesUiState.Content(
                notes = previewNotes(),
                versions = previewVersions(),
            ),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Notes form light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Notes form dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun NotesFormPreview() {
    RecipeTheme(dynamicColor = false) {
        NotesScreen(
            state = NotesUiState.Content(
                notes = previewNotes(),
                versions = previewVersions(),
                draft = NoteDraft(body = "Crisp the edges next time."),
            ),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Notes empty light", showBackground = true, widthDp = 390, heightDp = 900)
@Preview(
    name = "Notes empty dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 900,
)
@Composable
private fun NotesEmptyPreview() {
    RecipeTheme(dynamicColor = false) {
        NotesScreen(
            state = NotesUiState.Content(
                notes = emptyList(),
                versions = previewVersions(),
                draft = NoteDraft(),
            ),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Notes error light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Notes error dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun NotesErrorPreview() {
    RecipeTheme(dynamicColor = false) {
        NotesScreen(
            state = NotesUiState.Failed("That page was not found."),
            actions = previewActions(),
        )
    }
}

@Preview(name = "Notes loading light", showBackground = true, widthDp = 390, heightDp = 700)
@Preview(
    name = "Notes loading dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
    heightDp = 700,
)
@Composable
private fun NotesLoadingPreview() {
    RecipeTheme(dynamicColor = false) {
        NotesScreen(state = NotesUiState.Loading, actions = previewActions())
    }
}
