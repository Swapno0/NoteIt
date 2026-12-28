package com.noteit.app.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.noteit.app.model.ThemeMode

private val LightColors = lightColorScheme(
    primary = IndigoPrimary,
    onPrimary = SurfaceLight,
    primaryContainer = IndigoContainerLight,
    onPrimaryContainer = IndigoContainerDark,
    secondary = DriveBlue,
    onSecondary = SurfaceLight,
    background = SlateBackgroundLight,
    onBackground = TextPrimaryLight,
    surface = SurfaceLight,
    onSurface = TextPrimaryLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = TextSecondaryLight,
    outline = BorderLight,
    outlineVariant = BorderLight,
    error = ErrorRed
)

private val DarkColors = darkColorScheme(
    primary = IndigoPrimaryDark,
    onPrimary = SlateBackgroundDark,
    primaryContainer = IndigoContainerDark,
    onPrimaryContainer = IndigoContainerLight,
    secondary = DriveBlue,
    onSecondary = SurfaceLight,
    background = SlateBackgroundDark,
    onBackground = TextPrimaryDark,
    surface = SurfaceDark,
    onSurface = TextPrimaryDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = TextSecondaryDark,
    outline = BorderDark,
    outlineVariant = BorderDark,
    error = ErrorRed
)

private val Naruto = darkColorScheme(
    background = Color(0xFF050507),
    onBackground = Color(0xFFF5F3F0),
    surface = Color(0xFF08080A),
    onSurface = Color(0xFFF5F3F0),
    surfaceVariant = Color(0xFF121010),
    onSurfaceVariant = Color(0xFFB5A99E),
    surfaceTint = Color(0xFFFF6B00),
    surfaceDim = Color(0xFF050507),
    surfaceBright = Color(0xFF2B221C),
    surfaceContainerLowest = Color(0xFF040406),
    surfaceContainerLow = Color(0xFF0C0B0E),
    surfaceContainer = Color(0xFF121114),
    surfaceContainerHigh = Color(0xFF1A1615),
    surfaceContainerHighest = Color(0xFF231C18),
    primary = Color(0xFFFF6B00),
    onPrimary = Color(0xFF0A0A0C),
    primaryContainer = Color(0xFF3D1D06),
    onPrimaryContainer = Color(0xFFFFB26B),
    secondary = Color(0xFFFFA726),
    onSecondary = Color(0xFF0A0A0C),
    secondaryContainer = Color(0xFF3B2608),
    onSecondaryContainer = Color(0xFFFFD180),
    outline = Color(0xFF8C4612),
    outlineVariant = Color(0xFF2E221A),
    inversePrimary = Color(0xFF08080A),
    error = Color(0xFFFF5252)
)

private fun nightColors(background: Color, surface: Color, accent: Color, secondary: Color) =
    darkColorScheme(
        background = background,
        onBackground = lerp(accent, Color.White, 0.82f),
        surface = surface,
        onSurface = lerp(accent, Color.White, 0.82f),
        surfaceVariant = lerp(surface, accent, 0.12f),
        onSurfaceVariant = lerp(accent, Color.White, 0.55f),
        surfaceTint = accent,
        surfaceDim = background,
        surfaceBright = lerp(surface, accent, 0.18f),
        surfaceContainerLowest = background,
        surfaceContainerLow = surface,
        surfaceContainer = lerp(surface, accent, 0.05f),
        surfaceContainerHigh = lerp(surface, accent, 0.09f),
        surfaceContainerHighest = lerp(surface, accent, 0.14f),
        primary = accent,
        onPrimary = background,
        primaryContainer = lerp(surface, accent, 0.23f),
        onPrimaryContainer = Color.White,
        secondary = secondary,
        onSecondary = background,
        secondaryContainer = lerp(surface, secondary, 0.25f),
        onSecondaryContainer = Color.White,
        outline = lerp(surface, accent, 0.55f),
        outlineVariant = lerp(surface, accent, 0.22f),
        inversePrimary = surface
    )

private val Aurora = nightColors(Color(0xFF100E24), Color(0xFF201B3A), Color(0xFFC9ADFF), Color(0xFFFFAED5))
private val Inkwell = nightColors(Color(0xFF0B1324), Color(0xFF13203A), Color(0xFF7CB7FF), Color(0xFFA5C8FF))
private val Circuit = nightColors(Color(0xFF041416), Color(0xFF0B2327), Color(0xFF56EAC8), Color(0xFF81D8FF))

private val NarutoShapes = Shapes(
    RoundedCornerShape(4.dp), RoundedCornerShape(8.dp), RoundedCornerShape(12.dp),
    RoundedCornerShape(16.dp), RoundedCornerShape(20.dp)
)
private val AuroraShapes = Shapes(
    RoundedCornerShape(10.dp), RoundedCornerShape(16.dp), RoundedCornerShape(22.dp),
    RoundedCornerShape(28.dp), RoundedCornerShape(36.dp)
)
private val InkwellShapes = Shapes(
    RoundedCornerShape(2.dp), RoundedCornerShape(4.dp), RoundedCornerShape(6.dp),
    RoundedCornerShape(8.dp), RoundedCornerShape(12.dp)
)
private val CircuitShapes = Shapes(
    CutCornerShape(3.dp), CutCornerShape(5.dp), CutCornerShape(8.dp),
    CutCornerShape(10.dp), CutCornerShape(14.dp)
)

@Composable
fun NoteItTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val colors = when (themeMode) {
        ThemeMode.LIGHT -> LightColors
        ThemeMode.DARK -> DarkColors
        ThemeMode.NARUTO -> Naruto
        ThemeMode.AURORA -> Aurora
        ThemeMode.INKWELL -> Inkwell
        ThemeMode.CIRCUIT -> Circuit
    }
    val shapes = when (themeMode) {
        ThemeMode.NARUTO -> NarutoShapes
        ThemeMode.AURORA -> AuroraShapes
        ThemeMode.INKWELL -> InkwellShapes
        ThemeMode.CIRCUIT -> CircuitShapes
        else -> Shapes()
    }
    val typography = when (themeMode) {
        ThemeMode.NARUTO -> NarutoType
        ThemeMode.AURORA -> AuroraType
        ThemeMode.INKWELL -> InkwellType
        ThemeMode.CIRCUIT -> CircuitType
        else -> NoteItTypography
    }
    MaterialTheme(colorScheme = colors, shapes = shapes, typography = typography) {
        // Transparent and custom-tinted surfaces inherit this instead of Compose's default black.
        CompositionLocalProvider(LocalContentColor provides colors.onBackground, content = content)
    }
}
