package com.reciperepository.app.ui.chat

import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reciperepository.app.ui.appViewModel

/** The chat as a modal sheet on compact and medium widths. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatSheet(
    recipeId: String,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        dragHandle = { BottomSheetDefaults.DragHandle() },
    ) {
        ChatRoute(
            recipeId = recipeId,
            onOpenSettings = onOpenSettings,
            onOpenUrl = onOpenUrl,
            onClose = null,
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .imePadding(),
        )
    }
}

/** The chat as the recipe's side pane on large widths, at most 420 dp wide. */
@Composable
fun ChatPane(
    recipeId: String,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxHeight()
            .imePadding()
            .navigationBarsPadding(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        ChatRoute(
            recipeId = recipeId,
            onOpenSettings = onOpenSettings,
            onOpenUrl = onOpenUrl,
            onClose = onClose,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * The sheet and the pane share one ViewModel per recipe, so closing the sheet
 * and opening it again continues the same conversation.
 */
@Composable
private fun ChatRoute(
    recipeId: String,
    onOpenSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onClose: (() -> Unit)?,
    modifier: Modifier,
) {
    val viewModel = appViewModel(key = "chat-$recipeId") { container, _ ->
        ChatViewModel(
            recipeId = recipeId,
            recipeChat = container.recipeChat,
            chats = container.chats,
            recipes = container.recipes,
            settings = container.settings,
        )
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    ChatPanel(
        state = state,
        actions = viewModel.actions(onOpenSettings, onOpenUrl, onClose),
        modifier = modifier,
    )
}

/** The ViewModel's own actions plus the navigation the host supplies. */
internal fun ChatViewModel.actions(
    openSettings: () -> Unit,
    openUrl: (String) -> Unit,
    close: (() -> Unit)?,
): ChatActions = ChatActions(
    setQuestion = ::setQuestion,
    ask = ::ask,
    accept = ::accept,
    decline = ::decline,
    keepAsNote = ::keepAsNote,
    requestClear = ::requestClear,
    dismissClear = ::dismissClear,
    clear = ::clear,
    dismissNotice = ::dismissNotice,
    openSettings = openSettings,
    openUrl = openUrl,
    close = close,
)
