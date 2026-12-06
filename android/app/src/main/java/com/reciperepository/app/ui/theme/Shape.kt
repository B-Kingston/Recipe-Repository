package com.reciperepository.app.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.Shapes
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** Enamelware: soft, generous corners on trays, sheets, and tickets. */
val RecipeShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

/**
 * The plate, from Material 3 Expressive's shape library so a later morph can
 * animate it. Used for the hero plate and every dish thumbnail.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun plateShape(): Shape = MaterialShapes.Circle.toShape()

/** The soft, four-scalloped ticket stamp used by empty states. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ticketShape(): Shape = MaterialShapes.Cookie4Sided.toShape()
