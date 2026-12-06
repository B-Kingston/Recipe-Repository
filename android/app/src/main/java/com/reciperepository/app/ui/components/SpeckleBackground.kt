package com.reciperepository.app.ui.components

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.Random
import kotlin.math.roundToInt

/**
 * The enamel ground: a tile of scattered flecks, very low contrast, tiled like
 * the server's two coprime speckle sheets. It is off in dark by default; a
 * screen may opt in when it has checked the contrast.
 */
@Composable
fun Modifier.speckleBackground(
    enabled: Boolean = !isSystemInDarkTheme(),
    color: Color = MaterialTheme.colorScheme.onSurface,
): Modifier {
    val density = LocalDensity.current
    val brush = remember(enabled, color, density) {
        if (enabled) speckleBrush(color, density) else null
    }
    return if (brush == null) this else drawBehind { drawRect(brush) }
}

private const val TILE_DP = 220
private const val SPECKLES_PER_TILE = 64
private const val TILE_SEED = 7L

private fun speckleBrush(color: Color, density: Density): Brush {
    val tile = with(density) { TILE_DP.dp.toPx() }.roundToInt().coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val random = Random(TILE_SEED)
    repeat(SPECKLES_PER_TILE) { index ->
        paint.color = color.copy(alpha = if (index % 3 == 0) 0.12f else 0.06f).toArgb()
        canvas.drawCircle(
            random.nextFloat() * tile,
            random.nextFloat() * tile,
            density.density * (0.4f + random.nextFloat() * 0.9f),
            paint,
        )
    }
    val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    return object : ShaderBrush() {
        override fun createShader(size: Size): Shader = shader
    }
}

@Preview(name = "SpeckleBackground light", showBackground = true)
@Preview(
    name = "SpeckleBackground dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
)
@Composable
private fun SpeckleBackgroundPreview() {
    ComponentPreview {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .background(MaterialTheme.colorScheme.background)
                .speckleBackground(enabled = true),
        )
    }
}
