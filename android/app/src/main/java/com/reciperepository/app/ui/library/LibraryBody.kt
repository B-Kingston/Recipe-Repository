package com.reciperepository.app.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.data.repo.LibraryCard
import com.reciperepository.app.data.repo.fileLetter
import com.reciperepository.app.search.FolderRef
import com.reciperepository.app.search.LibraryResult
import com.reciperepository.app.search.Shelf
import com.reciperepository.app.search.Stack
import com.reciperepository.app.ui.components.EmptyState
import com.reciperepository.app.ui.components.ErrorState
import com.reciperepository.app.ui.components.LoadingState
import com.reciperepository.app.ui.components.navPillContentBottom
import com.reciperepository.app.ui.components.RecipeCard
import com.reciperepository.app.ui.components.SectionHeader
import com.reciperepository.app.ui.nav.sharedPlate
import java.io.File

/** The library's page area: a wait, a failure, or one of the server's library pages. */
@Composable
internal fun LibraryBody(
    content: LibraryContent,
    twoColumns: Boolean,
    actions: LibraryActions,
    photoFor: (LibraryCard) -> File?,
    modifier: Modifier = Modifier,
) {
    when (content) {
        LibraryContent.Loading -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LoadingState()
        }

        is LibraryContent.Failed -> Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            ErrorState(message = content.message, onRetry = actions.retry)
        }

        is LibraryContent.Ready -> LibraryBoard(
            result = content.result,
            twoColumns = twoColumns,
            actions = actions,
            photoFor = photoFor,
            modifier = modifier,
        )
    }
}

@Composable
private fun LibraryBoard(
    result: LibraryResult,
    twoColumns: Boolean,
    actions: LibraryActions,
    photoFor: (LibraryCard) -> File?,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp + navPillContentBottom()),
    ) {
        when (result) {
            is LibraryResult.Listing -> {
                result.folder?.let { folder ->
                    item(key = "folder-header") {
                        FolderPageHeader(folder, result.total, actions.closeFolder)
                    }
                }
                letterSections(result.recipes, twoColumns, photoFor, actions.openRecipe)
            }

            is LibraryResult.Stacks -> {
                item(key = "stacks-header") {
                    SectionHeader(
                        title = stringResource(result.shelf.labelRes),
                        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    )
                }
                items(result.stacks, key = { "stack-${it.folder.slug}" }) { stack ->
                    FolderStackCard(
                        stack = stack,
                        onClick = { actions.openFolder(FolderRef(result.shelf, stack.folder)) },
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
            }

            is LibraryResult.Search -> {
                item(key = "search-header") {
                    SearchPageHeader(result.query, actions.clearQuery)
                }
                result.folder?.let { folder ->
                    item(key = "open-folder") {
                        OpenFolderChip(folder) { actions.openFolder(folder) }
                    }
                }
                letterSections(result.recipes, twoColumns, photoFor, actions.openRecipe)
            }

            LibraryResult.EmptyLibrary -> item(key = "empty-library") {
                EmptyLibraryState(actions.addRecipe)
            }

            is LibraryResult.EmptyFolder -> {
                item(key = "folder-header") {
                    FolderPageHeader(result.folder, count = null, onClose = actions.closeFolder)
                }
                item(key = "empty-folder") {
                    EmptyState(
                        title = stringResource(R.string.library_empty_folder_title),
                        message = stringResource(R.string.library_empty_folder_message),
                    )
                }
            }

            is LibraryResult.NoMatch -> {
                item(key = "search-header") {
                    SearchPageHeader(result.query, actions.clearQuery)
                }
                item(key = "no-match") {
                    EmptyState(
                        title = stringResource(R.string.library_no_match_title),
                        message = stringResource(R.string.library_no_match_message, result.query),
                    )
                }
            }
        }
    }
}

private fun LazyListScope.letterSections(
    recipes: List<LibraryCard>,
    twoColumns: Boolean,
    photoFor: (LibraryCard) -> File?,
    onOpenRecipe: (LibraryCard) -> Unit,
) {
    recipes.groupBy { fileLetter(it.title) }.forEach { (letter, cards) ->
        stickyHeader(key = "letter-$letter") { LetterHeader(letter) }
        items(
            items = cards.chunked(if (twoColumns) 2 else 1),
            key = { row -> row.joinToString("|") { it.id } },
        ) { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                row.forEach { card ->
                    LibraryTicket(
                        card = card,
                        photoFor = photoFor,
                        onClick = { onOpenRecipe(card) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (row.size == 1 && twoColumns) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun LibraryTicket(
    card: LibraryCard,
    photoFor: (LibraryCard) -> File?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val photo = remember(card.thumbnailPath) { photoFor(card) }
    Column(modifier) {
        RecipeCard(
            title = card.title,
            onClick = onClick,
            photo = photo,
            totalTime = card.totalTime,
            cuisine = card.cuisine,
            thumbnailModifier = Modifier.sharedPlate(card.id),
        )
        if (card.added.isNotEmpty()) {
            Text(
                text = card.added,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LetterHeader(letter: Char) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Text(
            text = letter.toString(),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun FolderPageHeader(folder: FolderRef, count: Int?, onClose: () -> Unit) {
    val action: (@Composable RowScope.() -> Unit)? = if (count == null) {
        null
    } else {
        {
            Text(
                text = pluralStringResource(R.plurals.library_folder_count, count, count),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp)) {
        TextButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(
                    if (folder.shelf == Shelf.Folders) {
                        R.string.library_all_folders
                    } else {
                        R.string.library_all_cuisines
                    },
                ),
            )
        }
        SectionHeader(
            title = folder.folder.name,
            eyebrow = stringResource(folder.shelf.labelRes),
            action = action,
        )
    }
}

@Composable
private fun SearchPageHeader(query: String, onShowAll: () -> Unit) {
    SectionHeader(
        title = stringResource(R.string.library_results_for, query),
        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        eyebrow = stringResource(R.string.library_eyebrow_search),
        action = {
            TextButton(onClick = onShowAll) {
                Text(stringResource(R.string.library_show_all))
            }
        },
    )
}

@Composable
private fun OpenFolderChip(folder: FolderRef, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        label = { Text(stringResource(R.string.library_open_folder, folder.folder.name)) },
        leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun FolderStackCard(stack: Stack, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val countText = pluralStringResource(R.plurals.library_recipe_count, stack.count, stack.count)
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stack.folder.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Text(
                        text = stack.count.toString(),
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .clearAndSetSemantics { contentDescription = countText },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            stack.titles.forEach { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (stack.more > 0) {
                Text(
                    text = pluralStringResource(R.plurals.library_stack_more, stack.more, stack.more),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(onAddRecipe: () -> Unit) {
    EmptyState(
        title = stringResource(R.string.library_empty_title),
        message = stringResource(R.string.library_empty_message),
        modifier = Modifier.padding(top = 24.dp),
        action = {
            Button(onClick = onAddRecipe) {
                Text(stringResource(R.string.library_add_recipe))
            }
        },
    )
}
