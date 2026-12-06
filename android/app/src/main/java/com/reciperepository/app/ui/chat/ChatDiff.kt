package com.reciperepository.app.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.data.db.ChangeState
import com.reciperepository.app.data.repo.ChatMessage
import com.reciperepository.app.domain.DetailChange
import com.reciperepository.app.domain.DiffKind
import com.reciperepository.app.domain.ItemChange
import com.reciperepository.app.domain.ItemKind
import com.reciperepository.app.domain.ProposalView
import com.reciperepository.app.domain.Segment
import com.reciperepository.app.domain.proposalView

/**
 * The change an answer proposes, as the drawer lists it (recipe_chat.html and
 * recipe_chat_change.html): only what differs, with Accept and Deny. A stale
 * proposal explains that the recipe moved and can only be dismissed.
 */
@Composable
internal fun ChatProposal(message: ChatMessage, stale: Boolean, actions: ChatActions) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val fallbackLabel = stringResource(R.string.chat_suggested_change)
            Text(
                text = message.changeLabel.ifEmpty { fallbackLabel },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            val proposal = message.proposal
            when {
                message.changeState == ChangeState.Ready && proposal != null -> {
                    val view = remember(proposal, stale) { proposalView(proposal, stale) }
                    ProposalBody(view, message.id, actions)
                }

                message.changeState == ChangeState.Ready -> {
                    MutedText(stringResource(R.string.chat_proposal_gone))
                    TextButton(onClick = { actions.decline(message.id) }) {
                        Text(stringResource(R.string.chat_dismiss))
                    }
                }

                message.changeState == ChangeState.Applied ->
                    MutedText(stringResource(R.string.chat_change_saved))

                message.changeState == ChangeState.Discarded ->
                    MutedText(stringResource(R.string.chat_change_denied))

                else -> MutedText(stringResource(R.string.chat_change_not_made))
            }
        }
    }
}

@Composable
private fun ProposalBody(view: ProposalView, answerId: String, actions: ChatActions) {
    if (view.summary.isNotEmpty()) {
        MutedText(view.summary)
    }
    if (view.details.isNotEmpty()) {
        DiffHeading(stringResource(R.string.chat_details))
        view.details.forEach { DetailRow(it) }
    }
    if (view.ingredients.isNotEmpty()) {
        DiffHeading(stringResource(R.string.chat_ingredients))
        view.ingredients.forEach { ItemRow(it) }
    }
    if (view.steps.isNotEmpty()) {
        DiffHeading(stringResource(R.string.chat_method))
        view.steps.forEach { ItemRow(it) }
    }
    if (view.stale) {
        MutedText(stringResource(R.string.chat_stale))
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!view.stale) {
            Button(onClick = { actions.accept(answerId) }) {
                Text(stringResource(R.string.chat_accept))
            }
        }
        TextButton(onClick = { actions.decline(answerId) }) {
            Text(stringResource(if (view.stale) R.string.chat_dismiss else R.string.chat_deny))
        }
    }
}

@Composable
private fun DiffHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MutedText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DetailRow(detail: DetailChange) {
    val spoken = stringResource(R.string.chat_detail_spoken, detail.name, detail.before, detail.after)
    val deleted = SpanStyle(
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textDecoration = TextDecoration.LineThrough,
    )
    val inserted = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    Column(Modifier.padding(vertical = 2.dp)) {
        Text(
            text = detail.name,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = buildAnnotatedString {
                withStyle(deleted) { append(detail.before) }
                append(" → ")
                withStyle(inserted) { append(detail.after) }
            },
            modifier = Modifier.semantics { contentDescription = spoken },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ItemRow(change: ItemChange) {
    val label = stringResource(markerLabel(change.kind))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = markerGlyph(change.kind),
            modifier = Modifier
                .width(20.dp)
                .clearAndSetSemantics { contentDescription = label },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = markerColor(change.kind),
            textAlign = TextAlign.Center,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            val place = listOfNotNull(
                change.place.ifEmpty { null },
                change.movedFrom.ifEmpty { null }?.let { "($it)" },
            ).joinToString(" ")
            if (place.isNotEmpty()) {
                Text(
                    text = place,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // An added or removed line is already named by its marker; an edited one
            // also reads its words and which of them changed.
            val spoken = if (change.kind == ItemKind.Changed) {
                val words = change.words.joinToString(" ") { it.text }
                spokenChange(change.words)?.let { "$words. $it" }
            } else {
                null
            }
            Text(
                text = annotatedRuns(change.words),
                modifier = if (spoken == null) {
                    Modifier
                } else {
                    Modifier.semantics { contentDescription = spoken }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (change.uses.isNotEmpty()) {
                val usesText = annotatedUses(change.uses)
                val usesSpoken = spokenUses(change.uses)
                Text(
                    text = usesText,
                    modifier = Modifier.semantics { contentDescription = usesSpoken },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Spoken names for the item marker; the glyph alone reads "plus" to TalkBack. */
private fun markerLabel(kind: ItemKind): Int = when (kind) {
    ItemKind.Added -> R.string.chat_added
    ItemKind.Removed -> R.string.chat_removed
    ItemKind.Moved -> R.string.chat_moved
    ItemKind.Changed -> R.string.chat_changed
}

private fun markerGlyph(kind: ItemKind): String = when (kind) {
    ItemKind.Added -> "+"
    ItemKind.Removed -> "−"
    ItemKind.Moved -> "↕"
    ItemKind.Changed -> "~"
}

@Composable
private fun markerColor(kind: ItemKind): Color = when (kind) {
    ItemKind.Added -> MaterialTheme.colorScheme.primary
    ItemKind.Removed -> MaterialTheme.colorScheme.error
    ItemKind.Moved, ItemKind.Changed -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Runs with inserted words on the primary wash and deleted ones struck through, so neither reads by colour alone. */
@Composable
private fun annotatedRuns(segments: List<Segment>, separator: String = " "): AnnotatedString {
    val inserted = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        textDecoration = TextDecoration.Underline,
    )
    val deleted = SpanStyle(
        background = MaterialTheme.colorScheme.errorContainer,
        color = MaterialTheme.colorScheme.onErrorContainer,
        textDecoration = TextDecoration.LineThrough,
    )
    return buildAnnotatedString {
        segments.forEachIndexed { index, segment ->
            if (index > 0) append(separator)
            when (segment.kind) {
                DiffKind.Same -> append(segment.text)
                DiffKind.Insert -> withStyle(inserted) { append(segment.text) }
                DiffKind.Delete -> withStyle(deleted) { append(segment.text) }
            }
        }
    }
}

@Composable
private fun annotatedUses(uses: List<Segment>): AnnotatedString {
    val label = stringResource(R.string.chat_uses)
    val runs = annotatedRuns(uses, separator = "; ")
    return buildAnnotatedString {
        append(label)
        append(" ")
        append(runs)
    }
}

/** What TalkBack says beyond the visible words: which runs were removed or added. */
@Composable
private fun spokenChange(segments: List<Segment>): String? {
    val context = LocalContext.current
    val pieces = segments.mapNotNull { segment ->
        when (segment.kind) {
            DiffKind.Insert -> context.getString(R.string.chat_spoken_added, segment.text)
            DiffKind.Delete -> context.getString(R.string.chat_spoken_removed, segment.text)
            DiffKind.Same -> null
        }
    }
    return pieces.takeIf { it.isNotEmpty() }?.joinToString(", ")
}

@Composable
private fun spokenUses(uses: List<Segment>): String {
    val context = LocalContext.current
    val words = uses.joinToString("; ") { it.text }
    val changes = spokenChange(uses)
    return if (changes == null) {
        context.getString(R.string.chat_spoken_uses, words)
    } else {
        context.getString(R.string.chat_spoken_uses_changed, words, changes)
    }
}
