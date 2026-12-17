package com.reciperepository.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.reciperepository.app.R
import com.reciperepository.app.domain.ServesLink
import java.io.File

/**
 * The recipe page's opening: the dish on its plate beside the title, deck, and
 * the facts a cook checks before starting. Page actions live with the screen.
 *
 * The plate sits beside the copy from 560 dp wide and stacks above it on a
 * phone. Apply a shared-element key to [plateModifier] to fly it in from the
 * library card.
 */
@Composable
fun RecipeHero(
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    plateName: String = "",
    photo: File? = null,
    servings: Long? = null,
    prepMinutes: Long? = null,
    cookMinutes: Long? = null,
    /** When present, the Serves fact becomes the inline scaling picker. */
    servingsChoices: List<ServesLink> = emptyList(),
    onSelectServings: (Long) -> Unit = {},
    plateModifier: Modifier = Modifier,
    onPlateClick: (() -> Unit)? = null,
) {
    val plateLabel = stringResource(
        if (photo == null) R.string.recipe_add_photo else R.string.recipe_change_photo,
    )
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val wide = maxWidth >= 560.dp
        val copy: @Composable (Modifier) -> Unit = { copyModifier ->
            Column(
                modifier = copyModifier,
                horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.displaySmall,
                    textAlign = if (wide) TextAlign.Start else TextAlign.Center,
                )
                if (description.isNotEmpty()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = if (wide) TextAlign.Start else TextAlign.Center,
                    )
                }
                FactRow(
                    servings = servings,
                    prepMinutes = prepMinutes,
                    cookMinutes = cookMinutes,
                    servingsChoices = servingsChoices,
                    onSelectServings = onSelectServings,
                )
            }
        }
        if (wide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlateGlyph(
                    title = title,
                    plateName = plateName,
                    photo = photo,
                    size = 220.dp,
                    modifier = plateModifier,
                    onClick = onPlateClick,
                    contentDescription = if (onPlateClick == null) "Dish photo" else plateLabel,
                )
                copy(Modifier.weight(1f))
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                PlateGlyph(
                    title = title,
                    plateName = plateName,
                    photo = photo,
                    size = 170.dp,
                    modifier = plateModifier,
                    onClick = onPlateClick,
                    contentDescription = if (onPlateClick == null) "Dish photo" else plateLabel,
                )
                copy(Modifier)
            }
        }
    }
}

@Composable
private fun FactRow(
    servings: Long?,
    prepMinutes: Long?,
    cookMinutes: Long?,
    servingsChoices: List<ServesLink>,
    onSelectServings: (Long) -> Unit,
) {
    val hasServings = servingsChoices.isNotEmpty() || (servings != null && servings > 0)
    val hasPrep = prepMinutes != null && prepMinutes >= 0
    val hasCook = cookMinutes != null && cookMinutes >= 0
    if (!hasServings && !hasPrep && !hasCook) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (servingsChoices.isNotEmpty()) {
            ServingsSelector(choices = servingsChoices, onSelect = onSelectServings)
        } else if (servings != null && servings > 0) {
            FactPill(label = "Serves", value = servings.toString())
        }
        if (prepMinutes != null && prepMinutes >= 0) FactPill(label = "Prep", value = "$prepMinutes min")
        if (cookMinutes != null && cookMinutes >= 0) FactPill(label = "Cook", value = "$cookMinutes min")
    }
}

@Composable
private fun FactPill(label: String, value: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium)
            Text(text = value, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Preview(name = "RecipeHero light", showBackground = true, widthDp = 390)
@Preview(
    name = "RecipeHero dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
)
@Preview(name = "RecipeHero wide", showBackground = true, widthDp = 900)
@Composable
private fun RecipeHeroPreview() {
    ComponentPreview {
        RecipeHero(
            title = "Banana bread",
            description = "A soft loaf with a dark crust, best the day after baking.",
            plateName = "Banana bread",
            servings = 8,
            prepMinutes = 15,
            cookMinutes = 55,
        )
    }
}
