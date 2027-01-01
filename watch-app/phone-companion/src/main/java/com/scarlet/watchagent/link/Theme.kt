package com.scarlet.watchagent.link

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * DSH Go style slate palette.
 *
 * The token names mirror [MaterialTheme.colorScheme] so screens that read colors
 * through MaterialTheme (DshScreens, HealthUi, settings) pick up the new look
 * without touching their layout logic.
 */
object HubPalette {
    val Background = Color(0xFF0B0F17)
    val Surface = Color(0xFF141A23)
    val SurfaceVariant = Color(0xFF1C2430)
    val SurfaceElevated = Color(0xFF1A222E)
    val SurfaceHigh = Color(0xFF202A38)
    val SurfaceLow = Color(0xFF111721)
    val NavBar = Color(0xFF0E131C)

    val Outline = Color(0xFF2A3342)
    val OutlineSoft = Color(0xFF1F2733)

    val TextPrimary = Color(0xFFE7EBF3)
    val TextMuted = Color(0xFF8D98AA)
    val TextFaint = Color(0xFF6B7688)

    val Indigo = Color(0xFFA6B0FF)
    val IndigoSoft = Color(0xFFB9C1FF)
    val IndigoDeep = Color(0xFF7886FF)
    val OnIndigo = Color(0xFF10141F)
    val IndigoContainer = Color(0xFF252C44)
    val IndigoContainerHigh = Color(0xFF303A64)

    val Green = Color(0xFF6EE7B7)
    val GreenSoft = Color(0xFF16322B)
    val Amber = Color(0xFFFFC66D)
    val AmberSoft = Color(0xFF3A2C13)
    val Red = Color(0xFFFF7A8A)
    val RedSoft = Color(0xFF3B1620)
}

/** Shared dimensions so every tab keeps the same rhythm. */
val HubCardShape = RoundedCornerShape(20.dp)
val HubTileShape = RoundedCornerShape(14.dp)
val HubPillShape = RoundedCornerShape(50)
val HubButtonHeight = 46.dp
val HubButtonShape = RoundedCornerShape(14.dp)

/** Slightly muted 1dp hairline used on cards and tiles. */
@Composable
fun hubCardBorder() = androidx.compose.foundation.BorderStroke(
    width = 1.dp,
    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
)

private val HubDarkColors = darkColorScheme(
    primary = HubPalette.Indigo,
    onPrimary = HubPalette.OnIndigo,
    primaryContainer = HubPalette.IndigoContainer,
    onPrimaryContainer = Color(0xFFDCE1FF),
    inversePrimary = Color(0xFF4C5BC4),
    secondary = HubPalette.Green,
    onSecondary = Color(0xFF06281D),
    secondaryContainer = Color(0xFF143329),
    onSecondaryContainer = Color(0xFFB6F3DD),
    tertiary = HubPalette.Amber,
    onTertiary = Color(0xFF2C1D00),
    tertiaryContainer = HubPalette.AmberSoft,
    onTertiaryContainer = Color(0xFFFFE1B3),
    background = HubPalette.Background,
    onBackground = HubPalette.TextPrimary,
    surface = HubPalette.Surface,
    onSurface = HubPalette.TextPrimary,
    surfaceVariant = HubPalette.SurfaceVariant,
    onSurfaceVariant = HubPalette.TextMuted,
    surfaceTint = HubPalette.Indigo,
    inverseSurface = Color(0xFFE7EBF3),
    inverseOnSurface = Color(0xFF1A222E),
    error = HubPalette.Red,
    onError = Color(0xFF2B0A10),
    errorContainer = HubPalette.RedSoft,
    onErrorContainer = Color(0xFFFFD5DA),
    outline = HubPalette.Outline,
    outlineVariant = HubPalette.OutlineSoft,
    scrim = Color(0xFF000000),
    surfaceBright = HubPalette.SurfaceHigh,
    surfaceDim = HubPalette.Background,
    surfaceContainerLowest = HubPalette.NavBar,
    surfaceContainerLow = HubPalette.SurfaceLow,
    surfaceContainer = HubPalette.Surface,
    surfaceContainerHigh = HubPalette.SurfaceElevated,
    surfaceContainerHighest = HubPalette.SurfaceHigh,
)

private val HubTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = 0.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

private val HubShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun HubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HubDarkColors,
        typography = HubTypography,
        shapes = HubShapes,
        content = content,
    )
}
