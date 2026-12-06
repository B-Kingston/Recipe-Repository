package com.reciperepository.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/*
 * Enamelware colour. The pale-ground, cobalt-rim, enamel-red-accent palette is
 * the one in static/app.css; the surface containers replace its white enamel
 * trays and shallow dishes. The plate's chip is the only fixed dark mark: it
 * reads as a chip in both schemes and under dynamic colour.
 */

val PlateChip = Color(0xFF171A1F)

private val Cobalt = Color(0xFF1E3FA6)
private val EnamelRed = Color(0xFFC93A2F)
private val Ground = Color(0xFFE6EAEF)
private val Card = Color(0xFFFCFDFC)
private val Soft = Color(0xFFF0F3F8)
private val Ink = Color(0xFF18212C)
private val MutedInk = Color(0xFF4F5B68)
private val CobaltDeep = Color(0xFF142C78)
private val CobaltWash = Color(0xFFE4EAF8)
private val CobaltPale = Color(0xFFC9D4F2)
private val RedWash = Color(0xFFFFDAD5)
private val DarkCobalt = Color(0xFFB8C4FF)

internal val LightColors: ColorScheme = lightColorScheme(
    primary = Cobalt,
    onPrimary = Color.White,
    primaryContainer = CobaltWash,
    onPrimaryContainer = CobaltDeep,
    inversePrimary = DarkCobalt,
    secondary = MutedInk,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1E8F2),
    onSecondaryContainer = Color(0xFF1B2733),
    tertiary = EnamelRed,
    onTertiary = Color.White,
    tertiaryContainer = RedWash,
    onTertiaryContainer = Color(0xFF410001),
    background = Ground,
    onBackground = Ink,
    surface = Card,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE1E7EF),
    onSurfaceVariant = MutedInk,
    surfaceTint = Cobalt,
    inverseSurface = Color(0xFF2C3743),
    inverseOnSurface = Soft,
    error = EnamelRed,
    onError = Color.White,
    errorContainer = RedWash,
    onErrorContainer = Color(0xFF410001),
    outline = Color(0xFF757F8C),
    outlineVariant = Color(0xFFD5DCE6),
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFDCE2EA),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F9FB),
    surfaceContainer = Soft,
    surfaceContainerHigh = Color(0xFFE9EEF4),
    surfaceContainerHighest = Color(0xFFE2E8EF),
    primaryFixed = CobaltWash,
    primaryFixedDim = CobaltPale,
    onPrimaryFixed = Color(0xFF00105B),
    onPrimaryFixedVariant = CobaltDeep,
    secondaryFixed = Color(0xFFE1E8F2),
    secondaryFixedDim = Color(0xFFC4CBD6),
    onSecondaryFixed = Color(0xFF1B2733),
    onSecondaryFixedVariant = Color(0xFF3A4450),
    tertiaryFixed = RedWash,
    tertiaryFixedDim = Color(0xFFFFB4A8),
    onTertiaryFixed = Color(0xFF410001),
    onTertiaryFixedVariant = Color(0xFF930F05),
)

internal val DarkColors: ColorScheme = darkColorScheme(
    primary = DarkCobalt,
    onPrimary = Color(0xFF002585),
    primaryContainer = Color(0xFF0037B8),
    onPrimaryContainer = CobaltWash,
    inversePrimary = Cobalt,
    secondary = Color(0xFFC4CBD6),
    onSecondary = Color(0xFF2A313A),
    secondaryContainer = Color(0xFF3A4450),
    onSecondaryContainer = Color(0xFFDDE3EA),
    tertiary = Color(0xFFFFB4A8),
    onTertiary = Color(0xFF680400),
    tertiaryContainer = Color(0xFF930F05),
    onTertiaryContainer = RedWash,
    background = Color(0xFF11151C),
    onBackground = Color(0xFFE4E8EE),
    surface = Color(0xFF11151C),
    onSurface = Color(0xFFE4E8EE),
    surfaceVariant = Color(0xFF3E4753),
    onSurfaceVariant = Color(0xFFC2CBD6),
    surfaceTint = DarkCobalt,
    inverseSurface = Color(0xFFE4E8EE),
    inverseOnSurface = Color(0xFF2C3138),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF8C96A3),
    outlineVariant = Color(0xFF3E4753),
    scrim = Color.Black,
    surfaceBright = Color(0xFF373F4A),
    surfaceDim = Color(0xFF11151C),
    surfaceContainerLowest = Color(0xFF0C1015),
    surfaceContainerLow = Color(0xFF151A22),
    surfaceContainer = Color(0xFF1A2029),
    surfaceContainerHigh = Color(0xFF202731),
    surfaceContainerHighest = Color(0xFF262E39),
    primaryFixed = CobaltWash,
    primaryFixedDim = DarkCobalt,
    onPrimaryFixed = Color(0xFF00105B),
    onPrimaryFixedVariant = CobaltDeep,
    secondaryFixed = Color(0xFFE1E8F2),
    secondaryFixedDim = Color(0xFFC4CBD6),
    onSecondaryFixed = Color(0xFF1B2733),
    onSecondaryFixedVariant = Color(0xFF3A4450),
    tertiaryFixed = RedWash,
    tertiaryFixedDim = Color(0xFFFFB4A8),
    onTertiaryFixed = Color(0xFF410001),
    onTertiaryFixedVariant = Color(0xFF930F05),
)
