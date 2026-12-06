package com.reciperepository.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * Material 3 Expressive theme.
 *
 * The fallback schemes are Enamelware: cobalt [LightColors] on the pale enamel
 * ground, and a blue-black [DarkColors] for night cooking. Dynamic colour
 * (Android 12+) replaces the accents with the wallpaper's; it is off unless the
 * cook turns it on in Settings, so Enamelware is the default look.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RecipeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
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
