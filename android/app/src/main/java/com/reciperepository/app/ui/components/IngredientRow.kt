package com.reciperepository.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/**
 * One ingredient line: the amount in cobalt beside the ingredient. The caller
 * passes the amount already scaled for the chosen servings. Tap opens the
 * editor when [onClick] is set.
 */
@Composable
fun IngredientRow(
    text: String,
    quantity: String,
    modifier: Modifier = Modifier,
    unit: String = "",
    optional: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val interactive = if (onClick != null) {
        Modifier.clickable(onClick = onClick).heightIn(min = 48.dp)
    } else {
        Modifier
    }
    Row(
        modifier = modifier.fillMaxWidth().then(interactive).padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = listOf(quantity, unit).filter { it.isNotEmpty() }.joinToString(" "),
            modifier = Modifier.widthIn(min = 72.dp),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
        )
        Text(
            text = buildAnnotatedString {
                append(text)
                if (optional) {
                    append(" ")
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
                        append("(optional)")
                    }
                }
            },
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Preview(name = "IngredientRow light", showBackground = true)
@Preview(
    name = "IngredientRow dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun IngredientRowPreview() {
    ComponentPreview {
        IngredientRow(text = "plain flour", quantity = "200", unit = "g")
        IngredientRow(text = "fine sea salt", quantity = "1/2", unit = "tsp", optional = true)
        IngredientRow(text = "eggs", quantity = "2", onClick = {})
    }
}
