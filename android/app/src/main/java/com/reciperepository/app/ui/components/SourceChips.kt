package com.reciperepository.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.reciperepository.app.domain.Source

/**
 * The pages an answer or a recipe relied on, one chip per source. Tapping a
 * chip hands its URL to [onOpen], which opens a Custom Tab; a source without a
 * title shows its URL.
 */
@Composable
fun SourceChips(
    sources: List<Source>,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sources.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        sources.forEach { source ->
            AssistChip(
                onClick = { onOpen(source.url) },
                label = {
                    Text(
                        text = source.title.ifBlank { source.url },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                trailingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                modifier = Modifier.widthIn(max = 260.dp),
            )
        }
    }
}

@Preview(name = "SourceChips light", showBackground = true)
@Preview(
    name = "SourceChips dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun SourceChipsPreview() {
    ComponentPreview {
        SourceChips(
            sources = listOf(
                Source(title = "Serious Eats: the best banana bread", url = "https://www.seriouseats.com/banana-bread"),
                Source(title = "", url = "https://cooking.nytimes.com/recipes/1013989-banana-bread"),
            ),
            onOpen = {},
        )
    }
}
