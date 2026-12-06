package com.reciperepository.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.reciperepository.app.domain.Scale
import com.reciperepository.app.domain.ServesLink

/**
 * The recipe's servings choices as one connected button group. The choices and
 * the active one come from the domain [ServesLink]s; selecting one only changes
 * the displayed amounts, never the recipe. The group folds extra choices into
 * its overflow menu when the row is too narrow.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ServingsSelector(
    choices: List<ServesLink>,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (choices.isEmpty()) return
    val interactions = remember(choices.size) { List(choices.size) { MutableInteractionSource() } }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "SERVES",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ButtonGroup(
            // A fixed-width group breaks when it folds choices into the overflow
            // menu (it lowers maxWidth below the fixed minWidth); loosen the minimum.
            modifier = Modifier.weight(1f).wrapContentWidth(Alignment.Start),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
            overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        ) {
            choices.forEachIndexed { index, choice ->
                val interactionSource = interactions[index]
                customItem(
                    buttonGroupContent = {
                        ToggleButton(
                            checked = choice.active,
                            onCheckedChange = { checked -> if (checked) onSelect(choice.serves) },
                            modifier = Modifier.animateWidth(interactionSource),
                            shapes = connectedShapes(index, choices.size),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            interactionSource = interactionSource,
                        ) {
                            Text(choice.serves.toString())
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(choice.serves.toString()) },
                            onClick = {
                                onSelect(choice.serves)
                                state.dismiss()
                            },
                            trailingIcon = if (choice.active) {
                                { Icon(Icons.Filled.Check, contentDescription = null) }
                            } else {
                                null
                            },
                        )
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun connectedShapes(index: Int, count: Int): ToggleButtonShapes = when {
    count == 1 -> ToggleButtonShapes(
        shape = CircleShape,
        pressedShape = CircleShape,
        checkedShape = CircleShape,
    )

    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
    index == count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
}

@Preview(name = "ServingsSelector light", showBackground = true)
@Preview(
    name = "ServingsSelector dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun ServingsSelectorPreview() {
    ComponentPreview {
        ServingsSelector(choices = Scale.of(4, null).links(), onSelect = {})
        ServingsSelector(choices = Scale.of(24, 2).links(), onSelect = {})
    }
}
