package com.reciperepository.app.ui.components

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import kotlin.math.roundToInt

/**
 * The enamel ground, ported from the web's `body` background: the flecks of
 * `static/speckle.svg` (521 x 523) and `static/speckle-sparse.svg` (367 x 379,
 * offset 173, 89) tiled over each other. The coprime tile sizes keep the
 * overlay from repeating visibly. One CSS px is one dp.
 *
 * It is dimmer than the web: the web's `--speck` flecks are drawn at
 * [LIGHT_ALPHA] on the light ground and [DARK_ALPHA] on the dark one (the web
 * has no dark theme). [color] replaces `--speck`; the theme's dimming still
 * applies. The tiles are built once per screen density and shared by every
 * screen, so navigating allocates no bitmap.
 */
@Composable
fun Modifier.speckleBackground(
    enabled: Boolean = true,
    color: Color = Color.Unspecified,
): Modifier {
    if (!enabled) return this
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val speck = if (color.isSpecified) color else SPECK
    val argb = speck.copy(alpha = speck.alpha * if (dark) DARK_ALPHA else LIGHT_ALPHA).toArgb()
    val tiles = speckleTiles(LocalDensity.current.density)
    val paints = remember(tiles, argb) { tiles.paints(argb) }
    return drawBehind {
        drawIntoCanvas { canvas ->
            paints.forEach { canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, it) }
        }
    }
}

/** The web's `--speck`. */
private val SPECK = Color(0xFF7A8593)

/**
 * `--speck-light` (#A3ACB8) over the web's ground (#E6EAEF) is `--speck` at
 * about 61 %, so both fleck colours fit one alpha-only tile.
 */
private const val SPECK_LIGHT_SHARE = 0.61f

/** The web's dark fleck is 3.1:1 against the ground; this makes it about 1.7:1. */
private const val LIGHT_ALPHA = 0.5f

/** On the blue-black ground the flecks read lighter: about 1.5:1. */
private const val DARK_ALPHA = 0.3f

private class SpeckleTiles(val density: Float, val shaders: List<Shader>) {
    fun paints(argb: Int): List<Paint> = shaders.map { tile ->
        Paint().apply {
            shader = tile
            color = argb
        }
    }
}

@Volatile
private var cachedTiles: SpeckleTiles? = null

/** One set of tiles for the current density, built on first use. */
private fun speckleTiles(density: Float): SpeckleTiles =
    cachedTiles?.takeIf { it.density == density }
        ?: SpeckleTiles(
            density,
            listOf(
                tileShader(density, 521f, 523f, DENSE_SPECK, DENSE_SPECK_LIGHT, 0f, 0f),
                tileShader(density, 367f, 379f, SPARSE_SPECK, SPARSE_SPECK_LIGHT, 173f, 89f),
            ),
        ).also { cachedTiles = it }

/**
 * An alpha-only tile that the paint colour tints: about 2 MB for the dense
 * tile and 1 MB for the sparse one at 2.75x.
 */
private fun tileShader(
    density: Float,
    width: Float,
    height: Float,
    specks: FloatArray,
    lightSpecks: FloatArray,
    offsetX: Float,
    offsetY: Float,
): Shader {
    val bitmap = createBitmap(
        (width * density).roundToInt().coerceAtLeast(1),
        (height * density).roundToInt().coerceAtLeast(1),
        Bitmap.Config.ALPHA_8,
    )
    val canvas = Canvas(bitmap)
    canvas.scale(bitmap.width / width, bitmap.height / height)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    fun drawFlecks(flecks: FloatArray, alpha: Float) {
        paint.alpha = (alpha * 255).roundToInt()
        for (i in flecks.indices step 3) {
            canvas.drawCircle(flecks[i], flecks[i + 1], flecks[i + 2], paint)
        }
    }
    drawFlecks(specks, 1f)
    drawFlecks(lightSpecks, SPECK_LIGHT_SHARE)
    bitmap.prepareToDraw()
    return BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
        setLocalMatrix(Matrix().apply { setTranslate(offsetX * density, offsetY * density) })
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
                .speckleBackground(),
        )
    }
}

// The fleck data, copied from the web's SVGs (circles as x, y, r in CSS px);
// keep them in step.

// static/speckle.svg, fill #7a8593: 76 flecks as x, y, r
private val DENSE_SPECK = floatArrayOf(
    50.7f, 304.5f, 1.3f, 207.1f, 508.7f, 0.7f, 76.6f, 63.1f, 1.1f, 164.4f, 305.9f, 0.8f,
    454.4f, 380.6f, 0.6f, 499.4f, 42.3f, 0.8f, 162.1f, 302.0f, 0.9f, 201.5f, 349.0f, 0.9f,
    317.8f, 258.2f, 0.8f, 130.0f, 204.9f, 0.6f, 80.0f, 93.5f, 0.7f, 100.5f, 513.0f, 0.6f,
    319.3f, 38.5f, 0.9f, 132.4f, 182.3f, 0.6f, 254.3f, 509.5f, 0.8f, 54.8f, 179.8f, 1.1f,
    361.9f, 137.5f, 0.7f, 117.2f, 283.1f, 1.1f, 190.5f, 116.4f, 0.7f, 339.6f, 417.0f, 1.1f,
    386.3f, 46.1f, 0.7f, 484.7f, 227.1f, 0.7f, 112.0f, 262.1f, 0.8f, 303.6f, 471.3f, 1.0f,
    403.4f, 460.4f, 0.7f, 318.7f, 264.4f, 1.1f, 39.5f, 126.9f, 1.1f, 65.3f, 405.2f, 1.5f,
    207.9f, 254.9f, 1.6f, 225.1f, 269.6f, 0.7f, 60.3f, 478.7f, 0.6f, 268.1f, 258.7f, 0.8f,
    416.4f, 45.5f, 0.6f, 108.4f, 233.3f, 0.8f, 507.7f, 268.9f, 0.9f, 147.8f, 127.7f, 0.9f,
    284.8f, 128.9f, 1.4f, 130.3f, 404.9f, 0.6f, 305.4f, 206.5f, 1.1f, 46.0f, 23.7f, 0.6f,
    121.3f, 339.3f, 0.9f, 323.1f, 71.3f, 0.9f, 149.6f, 243.8f, 1.0f, 507.7f, 487.9f, 0.9f,
    494.6f, 70.8f, 1.0f, 60.3f, 191.5f, 0.9f, 84.2f, 495.0f, 0.9f, 74.7f, 180.5f, 0.8f,
    468.1f, 152.4f, 0.9f, 454.8f, 289.6f, 0.6f, 179.7f, 156.5f, 1.1f, 341.1f, 158.1f, 0.9f,
    236.2f, 174.7f, 0.9f, 101.5f, 49.1f, 0.6f, 215.4f, 216.8f, 0.9f, 390.8f, 260.5f, 0.8f,
    262.3f, 328.8f, 0.7f, 396.8f, 419.4f, 1.4f, 58.3f, 430.4f, 0.9f, 303.4f, 203.4f, 1.0f,
    458.9f, 248.7f, 0.7f, 36.9f, 259.3f, 0.7f, 98.8f, 117.9f, 1.1f, 172.2f, 98.3f, 1.6f,
    23.0f, 20.1f, 0.6f, 388.3f, 468.3f, 0.8f, 495.1f, 24.6f, 1.1f, 70.6f, 259.7f, 1.1f,
    85.1f, 223.4f, 0.6f, 91.5f, 71.0f, 1.1f, 280.4f, 403.6f, 0.8f, 98.0f, 124.2f, 1.0f,
    35.5f, 132.6f, 1.0f, 425.5f, 438.2f, 1.2f, 213.5f, 195.0f, 0.6f, 345.3f, 82.2f, 1.1f,
)
// static/speckle.svg, fill #a3acb8: 114 flecks as x, y, r
private val DENSE_SPECK_LIGHT = floatArrayOf(
    169.4f, 80.3f, 0.6f, 218.2f, 126.9f, 0.6f, 66.0f, 117.9f, 0.6f, 302.7f, 333.6f, 1.0f,
    293.8f, 323.3f, 1.0f, 94.9f, 406.7f, 0.8f, 218.2f, 395.0f, 0.9f, 183.0f, 259.8f, 0.6f,
    490.4f, 248.1f, 0.6f, 209.7f, 146.2f, 0.9f, 145.9f, 217.5f, 0.9f, 431.7f, 96.6f, 0.7f,
    192.9f, 295.9f, 1.5f, 321.3f, 352.9f, 1.1f, 204.9f, 209.1f, 1.1f, 29.2f, 2.1f, 0.6f,
    13.9f, 495.6f, 0.7f, 474.6f, 395.5f, 1.1f, 421.6f, 513.2f, 0.7f, 384.5f, 119.7f, 0.8f,
    513.6f, 412.1f, 0.7f, 496.5f, 234.1f, 1.7f, 251.5f, 513.3f, 0.6f, 202.9f, 371.3f, 0.7f,
    330.7f, 47.0f, 1.6f, 307.4f, 243.5f, 1.0f, 508.8f, 343.1f, 1.0f, 13.1f, 416.9f, 0.6f,
    218.6f, 70.0f, 1.4f, 80.5f, 267.0f, 0.7f, 403.2f, 79.7f, 1.0f, 289.7f, 171.2f, 1.0f,
    401.3f, 265.5f, 0.6f, 264.7f, 421.0f, 0.7f, 455.2f, 491.0f, 1.0f, 106.7f, 234.3f, 0.9f,
    132.9f, 73.2f, 1.1f, 49.7f, 191.9f, 0.9f, 11.3f, 174.0f, 1.0f, 142.6f, 472.2f, 0.7f,
    441.2f, 352.8f, 1.4f, 357.8f, 222.7f, 0.6f, 64.9f, 8.0f, 1.4f, 323.4f, 24.4f, 0.6f,
    137.4f, 96.0f, 1.5f, 11.4f, 132.0f, 1.1f, 425.4f, 226.3f, 0.9f, 161.1f, 113.7f, 0.7f,
    367.4f, 332.1f, 0.8f, 434.7f, 9.4f, 0.8f, 30.6f, 347.3f, 1.0f, 141.1f, 3.9f, 0.8f,
    2.6f, 200.1f, 1.0f, 304.7f, 276.6f, 1.1f, 407.3f, 311.6f, 1.1f, 79.3f, 377.8f, 0.6f,
    371.7f, 268.2f, 1.1f, 74.0f, 273.8f, 0.6f, 304.0f, 465.4f, 1.1f, 235.4f, 28.4f, 1.0f,
    255.0f, 3.7f, 1.1f, 466.2f, 49.7f, 1.1f, 132.4f, 40.6f, 1.1f, 472.7f, 151.1f, 1.1f,
    42.1f, 78.5f, 1.1f, 349.4f, 361.2f, 0.8f, 263.9f, 518.2f, 1.4f, 483.1f, 40.7f, 1.1f,
    390.1f, 437.5f, 0.7f, 451.8f, 41.7f, 1.6f, 147.1f, 28.8f, 1.1f, 130.9f, 139.9f, 0.7f,
    407.9f, 224.0f, 1.1f, 380.6f, 236.0f, 1.1f, 253.0f, 475.3f, 0.7f, 334.5f, 41.0f, 0.9f,
    192.4f, 422.1f, 0.6f, 465.6f, 201.6f, 0.9f, 440.8f, 455.0f, 0.6f, 482.9f, 483.7f, 0.9f,
    130.5f, 58.6f, 1.0f, 403.6f, 2.7f, 1.0f, 335.7f, 159.7f, 0.8f, 228.2f, 398.4f, 0.8f,
    279.9f, 519.1f, 0.8f, 214.9f, 339.2f, 0.7f, 350.7f, 220.0f, 1.1f, 193.4f, 257.8f, 1.1f,
    354.9f, 104.8f, 1.1f, 116.5f, 396.7f, 1.0f, 309.5f, 480.5f, 0.6f, 75.4f, 28.9f, 0.9f,
    370.1f, 165.1f, 0.6f, 345.5f, 198.5f, 0.8f, 58.3f, 42.6f, 0.9f, 66.0f, 502.5f, 0.8f,
    161.6f, 419.2f, 1.1f, 194.7f, 479.2f, 0.8f, 247.3f, 329.8f, 1.1f, 144.5f, 4.0f, 1.1f,
    35.8f, 430.7f, 1.1f, 495.2f, 202.6f, 0.9f, 359.8f, 80.5f, 0.8f, 407.2f, 311.2f, 0.9f,
    129.9f, 35.6f, 1.0f, 45.5f, 52.0f, 1.1f, 295.1f, 195.6f, 0.7f, 420.0f, 341.1f, 1.3f,
    63.6f, 100.4f, 1.5f, 194.4f, 451.5f, 0.8f, 345.7f, 5.3f, 1.1f, 114.5f, 193.4f, 0.7f,
    21.8f, 382.0f, 1.6f, 413.2f, 286.4f, 0.6f,
)
// static/speckle-sparse.svg, fill #7a8593: 19 flecks as x, y, r
private val SPARSE_SPECK = floatArrayOf(
    225.4f, 61.1f, 1.0f, 14.9f, 331.8f, 0.9f, 142.3f, 361.3f, 0.6f, 338.5f, 21.6f, 1.1f,
    28.5f, 238.0f, 0.8f, 115.0f, 7.7f, 0.6f, 258.6f, 6.1f, 0.9f, 154.2f, 145.9f, 0.7f,
    315.8f, 367.6f, 0.6f, 145.1f, 322.4f, 0.6f, 55.1f, 167.6f, 1.0f, 114.8f, 87.6f, 1.1f,
    103.7f, 346.0f, 0.6f, 151.3f, 95.4f, 0.8f, 9.7f, 240.6f, 1.1f, 328.8f, 278.4f, 0.8f,
    13.0f, 189.5f, 1.1f, 213.5f, 230.3f, 1.1f, 43.0f, 294.5f, 0.9f,
)
// static/speckle-sparse.svg, fill #a3acb8: 26 flecks as x, y, r
private val SPARSE_SPECK_LIGHT = floatArrayOf(
    166.2f, 211.9f, 1.4f, 215.2f, 71.2f, 1.1f, 69.6f, 169.5f, 1.0f, 253.7f, 17.7f, 1.7f,
    216.5f, 75.2f, 0.8f, 242.5f, 173.5f, 1.0f, 307.0f, 267.4f, 0.7f, 12.8f, 213.2f, 0.6f,
    205.0f, 169.8f, 1.1f, 109.6f, 29.5f, 1.0f, 7.6f, 140.3f, 0.7f, 177.6f, 217.5f, 0.7f,
    270.4f, 354.7f, 0.9f, 221.1f, 160.0f, 0.6f, 94.6f, 279.4f, 0.9f, 218.5f, 112.0f, 1.1f,
    47.9f, 181.7f, 1.0f, 209.7f, 51.3f, 0.9f, 240.5f, 261.2f, 0.7f, 337.3f, 180.0f, 0.8f,
    51.6f, 29.2f, 0.8f, 250.7f, 339.8f, 0.9f, 95.4f, 158.1f, 1.1f, 168.2f, 175.5f, 1.0f,
    12.8f, 227.5f, 0.7f, 6.1f, 114.9f, 0.7f,
)
