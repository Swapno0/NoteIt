package com.noteit.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val NoteItTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.5).sp
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

private fun styledType(family: FontFamily, weight: FontWeight) = with(NoteItTypography) {
    copy(
        headlineLarge = headlineLarge.copy(fontFamily = family, fontWeight = weight),
        headlineMedium = headlineMedium.copy(fontFamily = family, fontWeight = weight),
        headlineSmall = headlineSmall.copy(fontFamily = family, fontWeight = weight),
        titleLarge = titleLarge.copy(fontFamily = family, fontWeight = weight),
        titleMedium = titleMedium.copy(fontFamily = family, fontWeight = weight),
        titleSmall = titleSmall.copy(fontFamily = family, fontWeight = weight),
        labelLarge = labelLarge.copy(fontFamily = family),
        labelMedium = labelMedium.copy(fontFamily = family),
        labelSmall = labelSmall.copy(fontFamily = family)
    )
}

internal val NarutoType = styledType(FontFamily.SansSerif, FontWeight.ExtraBold)
internal val AuroraType = styledType(FontFamily.SansSerif, FontWeight.ExtraBold)
internal val InkwellType = styledType(FontFamily.Serif, FontWeight.Medium)
internal val CircuitType = styledType(FontFamily.Monospace, FontWeight.Bold)
