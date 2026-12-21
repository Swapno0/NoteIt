package com.noteit.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val colors = when (themeMode) {
        ThemeMode.SYSTEM -> if (isSystemInDarkTheme()) DarkColors else LightColors
        ThemeMode.LIGHT -> LightColors
        ThemeMode.DARK -> DarkColors
        ThemeMode.AURORA -> Aurora
        ThemeMode.INKWELL -> Inkwell
        ThemeMode.CIRCUIT -> Circuit
    }
    val shapes = when (themeMode) {
        ThemeMode.AURORA -> AuroraShapes
        ThemeMode.INKWELL -> InkwellShapes
        ThemeMode.CIRCUIT -> CircuitShapes
        else -> Shapes()
    }
    val typography = when (themeMode) {
        ThemeMode.AURORA -> AuroraType
        ThemeMode.INKWELL -> InkwellType
        ThemeMode.CIRCUIT -> CircuitType
        else -> NoteItTypography
    }
    MaterialTheme(colorScheme = colors, shapes = shapes, typography = typography, content = content)
}
