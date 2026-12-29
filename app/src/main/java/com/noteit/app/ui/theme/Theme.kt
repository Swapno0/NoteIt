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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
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

internal val DarkColors = darkColorScheme(
    primary = SamsungDarkPrimary,
    onPrimary = SamsungDarkOnPrimary,
    primaryContainer = SamsungDarkPrimaryContainer,
    onPrimaryContainer = SamsungDarkOnPrimaryContainer,
    secondary = SamsungDarkSecondary,
    onSecondary = SamsungDarkOnSecondary,
    secondaryContainer = SamsungDarkSecondaryContainer,
    onSecondaryContainer = SamsungDarkOnSecondaryContainer,
    tertiary = SamsungDarkTertiary,
    onTertiary = SamsungDarkOnTertiary,
    background = SamsungDarkBackground,
    onBackground = SamsungDarkTextPrimary,
    surface = SamsungDarkSurface,
    onSurface = SamsungDarkTextPrimary,
    surfaceVariant = SamsungDarkSurfaceVariant,
    onSurfaceVariant = SamsungDarkTextSecondary,
    surfaceTint = SamsungDarkPrimary,
    surfaceDim = SamsungDarkSurfaceDim,
    surfaceBright = SamsungDarkSurfaceBright,
    surfaceContainerLowest = SamsungDarkSurfaceContainerLowest,
    surfaceContainerLow = SamsungDarkSurfaceContainerLow,
    surfaceContainer = SamsungDarkSurfaceContainer,
    surfaceContainerHigh = SamsungDarkSurfaceContainerHigh,
    surfaceContainerHighest = SamsungDarkSurfaceContainerHighest,
    outline = SamsungDarkBorder,
    outlineVariant = SamsungDarkOutlineVariant,
    inverseSurface = Color(0xFFF2F2F2),
    inverseOnSurface = Color(0xFF111113),
    inversePrimary = Color(0xFFB71C1C),
    error = SamsungDarkError,
    onError = SamsungDarkOnError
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
private val Obsidian = darkColorScheme(
    background = Color(0xFF16181D),
    surface = Color(0xFF1E2128),
    surfaceVariant = Color(0xFF262A34),
    surfaceDim = Color(0xFF14161B),
    surfaceBright = Color(0xFF2B303B),
    surfaceContainerLowest = Color(0xFF13151A),
    surfaceContainerLow = Color(0xFF191C22),
    surfaceContainer = Color(0xFF1E2128),
    surfaceContainerHigh = Color(0xFF262A34),
    surfaceContainerHighest = Color(0xFF2B303B),
    primary = Color(0xFF4C8BF5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF2563EB),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFF528BFF),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF23304A),
    onSecondaryContainer = Color(0xFFDCE8FF),
    onBackground = Color(0xFFDCDFE4),
    onSurface = Color(0xFFDCDFE4),
    onSurfaceVariant = Color(0xFF858C9A),
    outline = Color(0xFF323744),
    outlineVariant = Color(0xFF2B2F3A),
    error = Color(0xFFE05252)
)
private val Circuit = nightColors(Color(0xFF041416), Color(0xFF0B2327), Color(0xFF56EAC8), Color(0xFF81D8FF))

private val NarutoShapes = Shapes(
    RoundedCornerShape(4.dp), RoundedCornerShape(8.dp), RoundedCornerShape(12.dp),
    RoundedCornerShape(16.dp), RoundedCornerShape(20.dp)
)
private val AuroraShapes = Shapes(
    RoundedCornerShape(10.dp), RoundedCornerShape(16.dp), RoundedCornerShape(22.dp),
    RoundedCornerShape(28.dp), RoundedCornerShape(36.dp)
)
private val ObsidianShapes = Shapes(
    RoundedCornerShape(4.dp), RoundedCornerShape(6.dp), RoundedCornerShape(8.dp),
    RoundedCornerShape(10.dp), RoundedCornerShape(14.dp)
)
private val CircuitShapes = Shapes(
    CutCornerShape(3.dp), CutCornerShape(5.dp), CutCornerShape(8.dp),
    CutCornerShape(10.dp), CutCornerShape(14.dp)
)

@Immutable
data class DocumentThemeTokens(
    val railBackground: Color,
    val sidebarBackground: Color,
    val editorCanvas: Color,
    val elevatedSurface: Color,
    val hairlineBorder: Color,
    val activePillBackground: Color,
    val activePillContent: Color,
    val headingPrimaryColor: Color,
    val headingTertiaryColor: Color,
    val bodyTextColor: Color,
    val mutedTextColor: Color,
    val linkColor: Color,
    val indentGuideColor: Color,
    val completedTaskColor: Color,
    val dangerColor: Color,
    val editorFontFamily: FontFamily,
    val chromeFontFamily: FontFamily
)

val LocalDocumentTheme = staticCompositionLocalOf {
    DocumentThemeTokens(
        railBackground = SamsungDarkBackground,
        sidebarBackground = SamsungDarkBackground,
        editorCanvas = SamsungDarkSurface,
        elevatedSurface = SamsungDarkSurfaceVariant,
        hairlineBorder = SamsungDarkOutlineVariant,
        activePillBackground = SamsungDarkPrimaryContainer,
        activePillContent = SamsungDarkOnPrimaryContainer,
        headingPrimaryColor = SamsungDarkPrimary,
        headingTertiaryColor = SamsungDarkTextPrimary,
        bodyTextColor = SamsungDarkTextPrimary,
        mutedTextColor = SamsungDarkTextSecondary,
        linkColor = SamsungDarkPrimary,
        indentGuideColor = SamsungDarkOutlineVariant,
        completedTaskColor = SuccessGreen,
        dangerColor = SamsungDarkError,
        editorFontFamily = FontFamily.SansSerif,
        chromeFontFamily = FontFamily.SansSerif
    )
}

@Composable
fun NoteItTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    fontThemeMode: ThemeMode = themeMode,
    content: @Composable () -> Unit
) {
    val colors = when (themeMode) {
        ThemeMode.LIGHT -> LightColors
        ThemeMode.DARK -> DarkColors
        ThemeMode.NARUTO -> Naruto
        ThemeMode.AURORA -> Aurora
        ThemeMode.OBSIDIAN -> Obsidian
        ThemeMode.CIRCUIT -> Circuit
    }
    val shapes = when (themeMode) {
        ThemeMode.NARUTO -> NarutoShapes
        ThemeMode.AURORA -> AuroraShapes
        ThemeMode.OBSIDIAN -> ObsidianShapes
        ThemeMode.CIRCUIT -> CircuitShapes
        else -> Shapes()
    }
    val typography = typographyFor(fontThemeMode)
    val themeFont = fontThemeMode.themeFontFamily()
    val documentTheme = DocumentThemeTokens(
        railBackground = when (themeMode) {
            ThemeMode.LIGHT, ThemeMode.DARK -> colors.background
            else -> colors.surfaceContainerLow
        },
        sidebarBackground = when (themeMode) {
            ThemeMode.LIGHT -> Color(0xFFF3F4F6)
            else -> colors.background
        },
        editorCanvas = colors.surface,
        elevatedSurface = colors.surfaceVariant,
        hairlineBorder = colors.outlineVariant,
        activePillBackground = colors.primaryContainer,
        activePillContent = colors.onPrimaryContainer,
        headingPrimaryColor = colors.primary,
        headingTertiaryColor = colors.onSurface,
        bodyTextColor = colors.onSurface,
        mutedTextColor = colors.onSurfaceVariant,
        linkColor = colors.primary,
        indentGuideColor = colors.outlineVariant,
        completedTaskColor = SuccessGreen,
        dangerColor = colors.error,
        editorFontFamily = themeFont,
        chromeFontFamily = themeFont
    )
    MaterialTheme(colorScheme = colors, shapes = shapes, typography = typography) {
        // Transparent and custom-tinted surfaces inherit this instead of Compose's default black.
        CompositionLocalProvider(
            LocalContentColor provides colors.onBackground,
            LocalDocumentTheme provides documentTheme,
            content = content
        )
    }
}
