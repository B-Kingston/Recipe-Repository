package com.reciperepository.app.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.tooling.preview.Preview
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.reciperepository.app.data.repo.plateInitial
import com.reciperepository.app.domain.charCount
import com.reciperepository.app.domain.splitWhitespace
import com.reciperepository.app.domain.trimUnicode
import com.reciperepository.app.ui.theme.PlateChip
import com.reciperepository.app.ui.theme.plateShape
import java.io.File

/**
 * The dish on its plate: a cobalt rim, a pale well, and the chip knocked out of
 * the rim. [plateName] (or the title's first letter) is sized like the server's
 * `plate_name_scale`; a [photo] fills the well instead.
 *
 * The plate is an illustration, so its lettering ignores the user's font scale
 * (the title beside it carries dynamic type). Pass [modifier] to attach a
 * shared-element key when it flies between the library and the recipe.
 */
@Composable
fun PlateGlyph(
    title: String,
    modifier: Modifier = Modifier,
    plateName: String = "",
    photo: File? = null,
    size: Dp = 240.dp,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = "Dish photo",
) {
    val plateText = plateName.trimUnicode().ifEmpty { plateInitial(title) }
    val textScale = plateNameScale(plateText)
    val rim = size * 0.117f
    val fontScale = LocalDensity.current.fontScale
    val rimColor = MaterialTheme.colorScheme.primary
    val plate = plateShape()
    val wellBrush = Brush.radialGradient(
        colors = listOf(
            MaterialTheme.colorScheme.surfaceContainerLowest,
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    )
    val clickableModifier = if (onClick == null) {
        Modifier
    } else {
        Modifier
            .clip(plate)
            .clickable(role = Role.Button, onClick = onClick)
            .then(
                if (contentDescription == null) {
                    Modifier
                } else {
                    Modifier.semantics { this.contentDescription = contentDescription }
                },
            )
    }
    Box(
        modifier = modifier
            .size(size)
            .shadow(elevation = 4.dp, shape = plate)
            .then(clickableModifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(color = rimColor, radius = this.size.minDimension / 2f)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(rim)
                .clip(plate)
                .background(wellBrush)
                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), plate),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = plateText,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.ExtraBold,
                fontSize = (size.value * 0.383f * textScale / fontScale).sp,
                lineHeight = (size.value * 0.364f * textScale / fontScale).sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
            if (photo != null) {
                val context = LocalContext.current
                // One cache key per photo, whatever the plate's size: the recipe hero
                // shows the library card's bitmap while its own larger one decodes,
                // so the shared plate never flies empty.
                val request = remember(photo) {
                    ImageRequest.Builder(context)
                        .data(photo)
                        .memoryCacheKey(photo.path)
                        .placeholderMemoryCacheKey(photo.path)
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = if (onClick == null) contentDescription else null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val chip = this.size.minDimension
            val chipWidth = chip * 0.042f
            val chipHeight = chip * 0.03f
            val topLeft = Offset(chip * -0.026f, chip * 0.769f)
            rotate(degrees = -30f, pivot = topLeft + Offset(chipWidth / 2f, chipHeight / 2f)) {
                drawOval(color = PlateChip, topLeft = topLeft, size = Size(chipWidth, chipHeight))
            }
        }
    }
}

/** A plate name's size relative to one initial: its longest word spans about the well. */
private fun plateNameScale(name: String): Float {
    val longest = name.splitWhitespace().maxOfOrNull { it.charCount() } ?: 0
    if (longest <= 1) return 1f
    return (1.65f / (0.68f * longest)).coerceIn(0.24f, 0.62f)
}

@Preview(name = "PlateGlyph light", showBackground = true)
@Preview(
    name = "PlateGlyph dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun PlateGlyphPreview() {
    ComponentPreview {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            PlateGlyph(title = "Roti", size = 170.dp)
            PlateGlyph(title = "Banana bread", plateName = "Banana bread", size = 170.dp)
        }
        PlateGlyph(title = "2048", plateName = "", size = 120.dp)
    }
}
