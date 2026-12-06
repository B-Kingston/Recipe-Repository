package com.reciperepository.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors: ColorScheme = lightColorScheme(
    primary = Cobalt,
    onPrimary = Color.White,
    primaryContainer = CobaltContainer,
    onPrimaryContainer = OnCobaltContainer,
    secondary = Color(0xFF5B5D72),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E1F9),
    onSecondaryContainer = Color(0xFF181A2C),
    tertiary = EnamelRed,
    onTertiary = Color.White,
    tertiaryContainer = EnamelRedContainer,
    onTertiaryContainer = OnEnamelRedContainer,
    error = EnamelRed,
    onError = Color.White,
    errorContainer = EnamelRedContainer,
    onErrorContainer = OnEnamelRedContainer,
    background = EnamelCream,
    onBackground = Ink,
    surface = EnamelCream,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE2E1EC),
    onSurfaceVariant = Color(0xFF45464F),
    outline = Color(0xFF757680),
    outlineVariant = Color(0xFFC5C6D0),
    inverseSurface = Color(0xFF303036),
    inverseOnSurface = Color(0xFFF2F0F9),
    inversePrimary = DarkCobalt,
    surfaceTint = Cobalt,
)

private val DarkColors: ColorScheme = darkColorScheme(
    primary = DarkCobalt,
    onPrimary = Color(0xFF002585),
    primaryContainer = DarkCobaltContainer,
    onPrimaryContainer = OnDarkCobaltContainer,
    secondary = Color(0xFFC4C5DD),
    onSecondary = Color(0xFF2D2F42),
    secondaryContainer = Color(0xFF434559),
    onSecondaryContainer = Color(0xFFE0E1F9),
    tertiary = DarkEnamelRed,
    onTertiary = Color(0xFF680400),
    tertiaryContainer = DarkEnamelRedContainer,
    onTertiaryContainer = OnDarkEnamelRedContainer,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF131318),
    onBackground = Color(0xFFE4E1E9),
    surface = Color(0xFF131318),
    onSurface = Color(0xFFE4E1E9),
    surfaceVariant = Color(0xFF45464F),
    onSurfaceVariant = Color(0xFFC5C6D0),
    outline = Color(0xFF8F909A),
    outlineVariant = Color(0xFF45464F),
    inverseSurface = Color(0xFFE4E1E9),
    inverseOnSurface = Color(0xFF303036),
    inversePrimary = Cobalt,
    surfaceTint = DarkCobalt,
)

/**
 * Material 3 Expressive theme.
 *
 * Dynamic colour (Android 12+) replaces the fallback schemes, which are seeded
 * from the web app's cobalt and enamel red.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RecipeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = RecipeShapes,
        typography = RecipeTypography,
        content = content,
    )
}
