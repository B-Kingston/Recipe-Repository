package com.reciperepository.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.reciperepository.app.R

// Bricolage Grotesque carries headings, plates and ticket titles; Geist carries
// everything read while cooking. Both are variable fonts. Each Font entry pins
// the weight axis for the requested weight; Bricolage defaults to its ExtraBold
// master when the axis is left alone, so every entry sets it explicitly.
private fun bricolage(weight: Int, size: Int) = Font(
    resId = R.font.bricolage_grotesque,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight),
        FontVariation.Setting("opsz", size.toFloat()),
    ),
)

private fun geist(weight: Int) = Font(
    resId = R.font.geist,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

private val BricolageGrotesque = FontFamily(
    bricolage(weight = 400, size = 18),
    bricolage(weight = 500, size = 20),
    bricolage(weight = 600, size = 24),
    bricolage(weight = 700, size = 32),
    bricolage(weight = 800, size = 48),
)

private val Geist = FontFamily(
    geist(weight = 400),
    geist(weight = 500),
    geist(weight = 600),
    geist(weight = 700),
)

private val GeistItalic = FontFamily(
    Font(
        resId = R.font.geist_italic,
        weight = FontWeight.W400,
        style = FontStyle.Italic,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
)

private fun bricolageStyle(
    size: Int,
    lineHeight: Int,
    weight: Int,
    letterSpacing: Double = 0.0,
) = TextStyle(
    fontFamily = BricolageGrotesque,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp,
)

private fun geistStyle(
    size: Int,
    lineHeight: Int,
    weight: Int,
    letterSpacing: Double,
    italic: Boolean = false,
) = TextStyle(
    fontFamily = if (italic) GeistItalic else Geist,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp,
)

val RecipeTypography = Typography(
    displayLarge = bricolageStyle(57, 64, 800, -0.5),
    displayMedium = bricolageStyle(45, 52, 800, -0.25),
    displaySmall = bricolageStyle(36, 44, 800, 0.0),
    headlineLarge = bricolageStyle(32, 40, 700, 0.0),
    headlineMedium = bricolageStyle(28, 36, 700, 0.0),
    headlineSmall = bricolageStyle(24, 32, 700, 0.0),
    titleLarge = bricolageStyle(22, 28, 700, 0.0),
    titleMedium = bricolageStyle(16, 24, 700, 0.15),
    titleSmall = bricolageStyle(14, 20, 600, 0.1),
    bodyLarge = geistStyle(16, 24, 400, 0.5),
    bodyMedium = geistStyle(14, 20, 400, 0.25),
    bodySmall = geistStyle(12, 16, 400, 0.4),
    labelLarge = geistStyle(14, 20, 700, 0.1),
    labelMedium = geistStyle(12, 16, 600, 0.5),
    labelSmall = geistStyle(11, 16, 600, 0.5),
)
