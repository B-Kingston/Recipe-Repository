package com.reciperepository.app.ui.chat

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.db.ChatRole
import com.reciperepository.app.data.db.ChatStatus
import com.reciperepository.app.data.repo.ChatMessage
import com.reciperepository.app.domain.ChatProposal
import com.reciperepository.app.domain.ProposedIngredient
import com.reciperepository.app.domain.ProposedStep
import com.reciperepository.app.domain.RecipeProposal
import com.reciperepository.app.domain.RecipeSnapshot
import com.reciperepository.app.domain.SnapshotIngredient
import com.reciperepository.app.domain.SnapshotStep
import com.reciperepository.app.domain.Source
import com.reciperepository.app.ui.components.ConfirmDialog
import com.reciperepository.app.ui.components.EmptyState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.components.SourceChips
import com.reciperepository.app.ui.theme.RecipeTheme

/** The chat's user actions, passed down from the navigation host. */
class ChatActions(
    val setQuestion: (String) -> Unit = {},
    val ask: (String) -> Unit = {},
    val accept: (String) -> Unit = {},
    val decline: (String) -> Unit = {},
    val keepAsNote: (String) -> Unit = {},
    val requestClear: () -> Unit = {},
    val dismissClear: () -> Unit = {},
    val clear: () -> Unit = {},
    val dismissNotice: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openUrl: (String) -> Unit = {},
    /** Null in the sheet, which closes through its drag handle and back gesture. */
    val close: (() -> Unit)? = null,
)

/**
 * The chat panel: the conversation, any proposal, and the ask field. Stateless;
 * the sheet and the side pane both show it (templates/recipe_chat.html).
 */
@Composable
fun ChatPanel(
    state: ChatUiState,
    actions: ChatActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        ChatHeader(state, actions)
        state.notice?.let { ChatNoticeBanner(it, actions.dismissNotice) }
        if (!state.enabled) {
            ChatOff(actions, Modifier.weight(1f))
        } else if (state.messages.isEmpty()) {
            ChatEmpty(Modifier.weight(1f))
        } else {
            ChatThread(state, actions, Modifier.weight(1f))
        }
        if (state.enabled) {
            ChatComposer(state, actions)
        }
    }
    if (state.confirmingClear) {
        ConfirmDialog(
            title = stringResource(R.string.chat_clear),
            message = stringResource(R.string.chat_clear_confirm),
            confirmLabel = stringResource(R.string.chat_clear),
            onConfirm = actions.clear,
            onDismissRequest = actions.dismissClear,
            destructive = true,
        )
    }
}

@Composable
private fun ChatHeader(state: ChatUiState, actions: ChatActions) {
    SectionHeader(
        title = stringResource(R.string.chat_title),
        modifier = Modifier.padding(start = 16.dp, top = 4.dp, end = 4.dp),
        action = {
            if (state.enabled && state.messages.isNotEmpty()) {
                TextButton(onClick = actions.requestClear) {
                    Text(stringResource(R.string.chat_clear))
                }
            }
            actions.close?.let { close ->
                IconButton(onClick = close) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.chat_close),
                    )
                }
            }
        },
    )
}

@Composable
private fun ChatNoticeBanner(notice: ChatNotice, onDismiss: () -> Unit) {
    val failure = notice is ChatNotice.Failure
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (failure) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 2.dp, end = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = noticeText(notice),
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (failure) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                },
            )
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.chat_dismiss),
                    tint = if (failure) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    },
                )
            }
        }
    }
}

@Composable
private fun noticeText(notice: ChatNotice): String = when (notice) {
    ChatNotice.Busy -> stringResource(R.string.chat_notice_busy)
    ChatNotice.Cleared -> stringResource(R.string.chat_notice_cleared)
    ChatNotice.Kept -> stringResource(R.string.chat_notice_kept)
    ChatNotice.ChangeApplied -> stringResource(R.string.chat_notice_change_applied)
    ChatNotice.ChangeDeclined -> stringResource(R.string.chat_notice_change_declined)
    ChatNotice.ChangeStale -> stringResource(R.string.chat_notice_change_stale)
    is ChatNotice.Failure -> notice.message
}

@Composable
private fun ChatEmpty(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
    ) {
        Text(
            text = stringResource(R.string.chat_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ChatOff(actions: ChatActions, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        EmptyState(
            title = stringResource(R.string.chat_off_title),
            message = stringResource(R.string.chat_off_message),
            action = {
                Button(onClick = actions.openSettings) {
                    Text(stringResource(R.string.chat_open_settings))
                }
            },
        )
    }
}

@Composable
private fun ChatThread(
    state: ChatUiState,
    actions: ChatActions,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size, state.pending) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.lastIndex)
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(state.messages, key = { it.id }) { message ->
            when (message.role) {
                ChatRole.User -> QuestionBubble(message.content)
                ChatRole.Change -> ChangeDivider(message.content)
                ChatRole.Assistant -> Answer(state, message, actions)
            }
        }
    }
}

@Composable
private fun QuestionBubble(content: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.primary,
        ) {
            Text(
                text = content,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

@Composable
private fun Answer(state: ChatUiState, message: ChatMessage, actions: ChatActions) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (message.status) {
            ChatStatus.Pending -> LoadingState(
                modifier = Modifier.widthIn(max = 340.dp),
                label = stringResource(R.string.chat_thinking),
            )

            ChatStatus.NeedsSettings, ChatStatus.Failed -> FailedBubble(message, actions)

            ChatStatus.Done -> {
                AnswerBubble(message.content)
                if (message.sources.isNotEmpty()) {
                    SourceChips(
                        sources = message.sources,
                        onOpen = actions.openUrl,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (message.id in state.keptAnswerIds) {
                    Text(
                        text = stringResource(R.string.chat_kept_notes),
                        modifier = Modifier.padding(start = 12.dp, top = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    TextButton(
                        onClick = { actions.keepAsNote(message.id) },
                        modifier = Modifier.padding(top = 2.dp),
                    ) {
                        Text(stringResource(R.string.chat_keep_note))
                    }
                }
                if (message.changeState != ChangeState.None) {
                    ChatProposal(
                        message = message,
                        stale = message.id in state.staleAnswerIds,
                        actions = actions,
                    )
                }
            }
        }
    }
}

@Composable
private fun AnswerBubble(content: String) {
    Surface(
        modifier = Modifier.widthIn(max = 340.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = content,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun FailedBubble(message: ChatMessage, actions: ChatActions) {
    Surface(
        modifier = Modifier.widthIn(max = 340.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, top = 10.dp, end = 8.dp, bottom = 4.dp)) {
            Text(
                text = message.content,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (message.status == ChatStatus.NeedsSettings) {
                TextButton(
                    onClick = actions.openSettings,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text(stringResource(R.string.chat_open_settings))
                }
            }
        }
    }
}

@Composable
private fun ChangeDivider(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
        )
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
            Text(
                text = stringResource(R.string.chat_change_here, label),
                modifier = Modifier
                    .widthIn(max = 260.dp)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                textAlign = TextAlign.Center,
            )
        }
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
        )
    }
}

@Composable
private fun ChatComposer(state: ChatUiState, actions: ChatActions) {
    val label = stringResource(R.string.chat_question_label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = state.question,
            onValueChange = actions.setQuestion,
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = label },
            enabled = !state.pending,
            placeholder = { Text(stringResource(R.string.chat_question_placeholder)) },
            maxLines = 4,
            shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = { if (state.canAsk) actions.ask(state.question) },
            ),
        )
        Button(
            onClick = { actions.ask(state.question) },
            enabled = state.canAsk,
        ) {
            Text(stringResource(R.string.chat_ask))
        }
    }
}

private fun previewMessage(
    id: String,
    role: ChatRole,
    content: String,
    status: ChatStatus = ChatStatus.Done,
    changeLabel: String = "",
    changeState: ChangeState = ChangeState.None,
    proposal: ChatProposal? = null,
    sources: List<Source> = emptyList(),
): ChatMessage = ChatMessage(
    id = id,
    role = role,
    content = content,
    status = status,
    changeLabel = changeLabel,
    changeState = changeState,
    proposal = proposal,
    proposalBase = "2026-12-06T09:00:00Z",
    sources = sources,
    createdAt = "2026-12-06T09:00:00Z",
)

private val previewBefore = RecipeSnapshot(
    schemaVersion = 1,
    title = "Shakshuka",
    plateName = "Shakshuka",
    description = "Eggs poached in a spiced tomato sauce.",
    servings = 4,
    prepMinutes = 10,
    cookMinutes = 25,
    ingredients = listOf(
        SnapshotIngredient("eggs", "6", "", false),
        SnapshotIngredient("tomatoes", "800", "g", false),
        SnapshotIngredient("olive oil", "2", "tbsp", true),
    ),
    steps = listOf(
        SnapshotStep("Sizzle the olive oil in a wide pan.", listOf("2 tbsp olive oil")),
        SnapshotStep("Simmer the tomatoes until thick.", listOf("800 g tomatoes")),
        SnapshotStep("Crack in the eggs, cover, and poach.", listOf("6 eggs")),
    ),
)

private val previewProposal = ChatProposal(
    before = previewBefore,
    after = RecipeProposal(
        title = "Smoky shakshuka",
        description = previewBefore.description,
        servings = 6,
        prepMinutes = 10,
        cookMinutes = 25,
        ingredients = listOf(
            ProposedIngredient(from = 0, name = "eggs", quantity = "6"),
            ProposedIngredient(from = 1, name = "tomatoes", quantity = "1", unit = "kg"),
            ProposedIngredient(from = 2, name = "olive oil", quantity = "2", unit = "tbsp", optional = true),
            ProposedIngredient(name = "smoked paprika", quantity = "1", unit = "tsp"),
        ),
        steps = listOf(
            ProposedStep(from = 0, text = "Sizzle the olive oil with the paprika in a wide pan.", ingredients = listOf("2 tbsp olive oil", "1 tsp smoked paprika")),
            ProposedStep(from = 1, text = previewBefore.steps[1].text, ingredients = previewBefore.steps[1].ingredients),
            ProposedStep(from = 2, text = previewBefore.steps[2].text, ingredients = previewBefore.steps[2].ingredients),
            ProposedStep(text = "Serve with warm bread.", ingredients = emptyList()),
        ),
    ),
)

private val previewConversation = ChatUiState(
    messages = listOf(
        previewMessage("q1", ChatRole.User, "Is there a substitute for the olive oil?"),
        previewMessage(
            "a1",
            ChatRole.Assistant,
            "Any neutral oil works; use half the amount if it is strongly flavoured.",
            sources = listOf(Source("Serious Eats: cooking oils", "https://www.seriouseats.com/oils")),
        ),
        previewMessage("q2", ChatRole.User, "Make it smoky and serve six."),
        previewMessage(
            "a2",
            ChatRole.Assistant,
            "Added smoked paprika, raised the servings, and kept the oil.",
            changeLabel = "Smoky and larger",
            changeState = ChangeState.Ready,
            proposal = previewProposal,
        ),
    ),
    keptAnswerIds = setOf("a1"),
    staleAnswerIds = emptySet(),
)

@Preview(name = "Chat light", showBackground = true, widthDp = 411, heightDp = 780)
@Preview(
    name = "Chat dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 780,
)
@Composable
private fun ChatConversationPreview() {
    RecipeTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            ChatPanel(
                state = previewConversation,
                actions = ChatActions(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(780.dp),
            )
        }
    }
}

@Preview(name = "Chat empty light", showBackground = true, widthDp = 411, heightDp = 780)
@Preview(
    name = "Chat empty dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 780,
)
@Composable
private fun ChatEmptyPreview() {
    RecipeTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            ChatPanel(
                state = ChatUiState(),
                actions = ChatActions(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(780.dp),
            )
        }
    }
}

@Preview(name = "Chat pending light", showBackground = true, widthDp = 411, heightDp = 780)
@Preview(
    name = "Chat pending dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 780,
)
@Composable
private fun ChatPendingPreview() {
    val state = ChatUiState(
        messages = listOf(
            previewMessage("q1", ChatRole.User, "How long can this sit before serving?"),
            previewMessage("a1", ChatRole.Assistant, "", status = ChatStatus.Pending),
        ),
        pending = true,
        question = "",
    )
    RecipeTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            ChatPanel(
                state = state,
                actions = ChatActions(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(780.dp),
            )
        }
    }
}

@Preview(name = "Chat failed light", showBackground = true, widthDp = 411, heightDp = 780)
@Preview(
    name = "Chat failed dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 780,
)
@Composable
private fun ChatFailedPreview() {
    val state = ChatUiState(
        messages = listOf(
            previewMessage("q1", ChatRole.User, "Can I swap the eggs?"),
            previewMessage(
                "a1",
                ChatRole.Assistant,
                "The AI service is not configured. Authorise Codex, connect your Claude subscription, or add an API endpoint from the Settings page.",
                status = ChatStatus.NeedsSettings,
            ),
        ),
        notice = ChatNotice.Failure(
            "The AI service is not configured. Authorise Codex, connect your Claude subscription, or add an API endpoint from the Settings page.",
        ),
    )
    RecipeTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            ChatPanel(
                state = state,
                actions = ChatActions(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(780.dp),
            )
        }
    }
}

@Preview(name = "Chat off light", showBackground = true, widthDp = 411, heightDp = 780)
@Preview(
    name = "Chat off dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 411,
    heightDp = 780,
)
@Composable
private fun ChatOffPreview() {
    RecipeTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            ChatPanel(
                state = ChatUiState(enabled = false),
                actions = ChatActions(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(780.dp),
            )
        }
    }
}
