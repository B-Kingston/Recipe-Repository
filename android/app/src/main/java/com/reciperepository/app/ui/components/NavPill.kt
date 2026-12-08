package com.reciperepository.app.ui.components

import android.content.res.Configuration
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** One destination in a [NavPill]. */
@Immutable
data class NavPillItem(val label: String, val icon: ImageVector)

/** The pill's measurements, shared with the screens that scroll under it. */
object NavPillDefaults {
    /** Height of the pill at the default font scale. */
    val Height: Dp = 68.dp

    /** Gap between the pill and the navigation bar. */
    val Margin: Dp = 12.dp

    /** Space a screen under the pill leaves below its last item, above the system bar. */
    val Clearance: Dp = Height + Margin + 8.dp

    /** The pill's test tag; its tabs carry their label as text. */
    const val TAG: String = "nav-pill"
}

/**
 * Extra bottom space a screen leaves for the floating nav pill: [NavPillDefaults.Clearance]
 * on the destinations that show it, zero everywhere else (and in tests and previews).
 */
val LocalNavPillClearance = staticCompositionLocalOf { 0.dp }

/**
 * Bottom content padding for a screen that scrolls under the pill and the
 * navigation bar: the bar's inset plus [LocalNavPillClearance].
 */
@Composable
fun navPillContentBottom(): Dp =
    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + LocalNavPillClearance.current

/**
 * What a glass surface blurs: everything drawn by the composable that carries
 * [glassSource]. The source records its drawing into [layer] once and draws it
 * normally; the glass draws the same layer again, offset, through a blur.
 */
@Stable
class GlassBackdrop internal constructor(internal val layer: GraphicsLayer) {
    internal var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberGlassBackdrop(): GlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/**
 * Records this content into [backdrop] so a [NavPill] drawn above it can blur it.
 * Below Android 12 there is no RenderEffect, so nothing is recorded and the pill
 * falls back to a denser tint.
 */
fun Modifier.glassSource(backdrop: GlassBackdrop): Modifier =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        this
    } else {
        this
            .onGloballyPositioned { backdrop.origin = it.positionInRoot() }
            .drawWithContent {
                backdrop.layer.record { this@drawWithContent.drawContent() }
                drawLayer(backdrop.layer)
            }
    }

/**
 * A floating frosted-glass pill of top-level destinations. The content behind it
 * is blurred and lifted in saturation (Android 12+), under a translucent tint, a
 * top sheen, and a light hairline rim. The selected item sits on a cobalt
 * indicator that stretches towards its new place: the leading edge moves on the
 * fast spatial spring, the trailing edge follows on the default one. A press
 * squeezes the item on the fast spring.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NavPill(
    items: List<NavPillItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: GlassBackdrop? = null,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val dark = colors.background.luminance() < 0.5f
    val blurred = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val tint = when {
        !blurred -> colors.surfaceContainerHigh.copy(alpha = 0.94f)
        dark -> colors.surfaceContainerHigh.copy(alpha = 0.3f)
        else -> colors.surface.copy(alpha = 0.26f)
    }
    val rim = listOf(
        Color.White.copy(alpha = if (dark) 0.24f else 0.9f),
        Color.White.copy(alpha = if (dark) 0.06f else 0.35f),
    )
    val sheen = Color.White.copy(alpha = if (dark) 0.06f else 0.16f)
    val shadow = Color.Black.copy(alpha = if (dark) 0.6f else 0.22f)
    val blurLayer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }

    val interactions = remember(items.size) { List(items.size) { MutableInteractionSource() } }
    val selectedPressed by interactions[selectedIndex].collectIsPressedAsState()
    val indicatorScale by animateFloatAsState(
        targetValue = if (selectedPressed) PRESSED_SCALE else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "indicator press",
    )
    var cell by remember { mutableFloatStateOf(0f) }
    val left = remember { Animatable(0f) }
    val right = remember { Animatable(0f) }
    var placed by remember { mutableStateOf(false) }
    val lead = motion.fastSpatialSpec<Float>()
    val trail = motion.defaultSpatialSpec<Float>()
    LaunchedEffect(selectedIndex, cell) {
        if (cell == 0f) return@LaunchedEffect
        val start = selectedIndex * cell
        val end = start + cell
        if (!placed) {
            left.snapTo(start)
            right.snapTo(end)
            placed = true
            return@LaunchedEffect
        }
        val forward = start > left.value
        launch { left.animateTo(start, if (forward) trail else lead) }
        launch { right.animateTo(end, if (forward) lead else trail) }
    }

    Box(
        modifier = modifier
            .testTag(NavPillDefaults.TAG)
            .shadow(18.dp, CircleShape, ambientColor = shadow, spotColor = shadow)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .drawWithCache {
                val outline = CircleShape.createOutline(size, layoutDirection, this)
                val path = Path().apply { addOutline(outline) }
                val hairline = 1.dp.toPx()
                val rimOutline = CircleShape.createOutline(
                    Size(size.width - hairline, size.height - hairline),
                    layoutDirection,
                    this,
                )
                val rimBrush = Brush.verticalGradient(rim)
                val sheenBrush = Brush.verticalGradient(0f to sheen, 0.55f to Color.Transparent)
                val pad = BLUR_RADIUS.toPx()
                if (blurred) {
                    blurLayer.renderEffect = glassEffect(pad)
                }
                onDrawBehind {
                    if (blurred && backdrop != null) {
                        // Record a margin of the content around the pill so the blur
                        // reaches its edges with real colour instead of clamped pixels.
                        val offset = origin - backdrop.origin
                        val layerSize = IntSize(
                            (size.width + 2 * pad).roundToInt(),
                            (size.height + 2 * pad).roundToInt(),
                        )
                        blurLayer.record(this, layoutDirection, layerSize) {
                            translate(pad - offset.x, pad - offset.y) { drawLayer(backdrop.layer) }
                        }
                        clipPath(path) { translate(-pad, -pad) { drawLayer(blurLayer) } }
                    }
                    drawPath(path, tint)
                    drawPath(path, sheenBrush)
                    translate(hairline / 2, hairline / 2) {
                        drawOutline(rimOutline, rimBrush, style = Stroke(hairline))
                    }
                }
            }
            .padding(PILL_PADDING),
    ) {
        Layout(
            modifier = Modifier
                .selectableGroup()
                .onSizeChanged { cell = it.width.toFloat() / items.size }
                .drawBehind {
                    if (!placed) return@drawBehind
                    val width = (right.value - left.value) * indicatorScale
                    val height = size.height * indicatorScale
                    val center = (left.value + right.value) / 2
                    drawRoundRect(
                        color = colors.primary,
                        topLeft = Offset(center - width / 2, (size.height - height) / 2),
                        size = Size(width, height),
                        cornerRadius = CornerRadius(height / 2),
                    )
                },
            content = {
                items.forEachIndexed { index, item ->
                    NavPillTab(
                        item = item,
                        selected = index == selectedIndex,
                        interactionSource = interactions[index],
                        onClick = { onSelect(index) },
                    )
                }
            },
        ) { measurables, constraints ->
            // Every tab is as wide as the widest, so the indicator keeps one size.
            val widest = measurables.maxOf { it.maxIntrinsicWidth(constraints.maxHeight) }
            val fit = if (constraints.hasBoundedWidth) constraints.maxWidth / items.size else widest
            val width = maxOf(widest, MIN_TAB_WIDTH.roundToPx()).coerceAtMost(fit)
            val placeables = measurables.map { it.measure(Constraints.fixedWidth(width)) }
            val height = placeables.maxOf { it.height }
            layout(width * items.size, height) {
                placeables.forEachIndexed { index, placeable ->
                    placeable.place(index * width, (height - placeable.height) / 2)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NavPillTab(
    item: NavPillItem,
    selected: Boolean,
    interactionSource: MutableInteractionSource,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) PRESSED_SCALE else 1f,
        animationSpec = motion.fastSpatialSpec(),
        label = "tab press",
    )
    val content by animateColorAsState(
        targetValue = if (selected) colors.onPrimary else colors.onSurface,
        animationSpec = motion.defaultEffectsSpec(),
        label = "tab content",
    )
    Column(
        modifier = Modifier
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .defaultMinSize(minHeight = MIN_TAB_HEIGHT)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(item.icon, contentDescription = null, tint = content, modifier = Modifier.size(24.dp))
        Text(
            text = item.label,
            color = content,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Blur, then lift saturation so colours glow through the frost as on iOS. */
@RequiresApi(Build.VERSION_CODES.S)
private fun glassEffect(radius: Float): androidx.compose.ui.graphics.RenderEffect {
    val blur = android.graphics.RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)
    val saturate = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(GLASS_SATURATION) })
    return android.graphics.RenderEffect.createColorFilterEffect(saturate, blur).asComposeRenderEffect()
}

private val BLUR_RADIUS = 14.dp
private val PILL_PADDING = 6.dp
private val MIN_TAB_WIDTH = 76.dp
private val MIN_TAB_HEIGHT = 56.dp
private const val PRESSED_SCALE = 0.9f
private const val GLASS_SATURATION = 1.6f

@Preview(name = "NavPill light", showBackground = true, widthDp = 390)
@Preview(
    name = "NavPill dark",
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true,
    widthDp = 390,
)
@Composable
private fun NavPillPreview() {
    ComponentPreview {
        NavPill(
            items = listOf(
                NavPillItem("Library", Icons.AutoMirrored.Filled.MenuBook),
                NavPillItem("Add", Icons.Filled.AddCircle),
                NavPillItem("Settings", Icons.Filled.Settings),
            ),
            selectedIndex = 0,
            onSelect = {},
        )
    }
}
