package com.vlcxplayer.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

data class XPlayerColors(
    val bg: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val border: Color,
    val isOled: Boolean
)

val LocalXColors = staticCompositionLocalOf {
    XPlayerColors(
        bg = OledBg,
        surface = OledSurface,
        surfaceElevated = OledSurfaceElevated,
        border = OledBorder,
        isOled = true
    )
}

private val VeloShapes = Shapes(
    extraSmall = RoundedCornerShape(3.dp),
    small = RoundedCornerShape(5.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(10.dp),
    extraLarge = RoundedCornerShape(12.dp)
)

internal fun paletteColors(oled: Boolean, palette: VeloPalette) = XPlayerColors(
    bg = if (oled) OledBg else lerp(XBgDark, palette.fill, 0.055f),
    surface = lerp(if (oled) OledSurface else XSurfaceDark, palette.fill, 0.065f),
    surfaceElevated = lerp(if (oled) OledSurfaceElevated else XSurfaceElevated, palette.fill, 0.10f),
    border = lerp(if (oled) OledBorder else XSurfaceHighlight, palette.bright, 0.12f),
    isOled = oled
)

private val XPlayerTypography = Typography(
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        letterSpacing = (-0.3).sp,
        color = XTextPrimary
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        letterSpacing = (-0.1).sp,
        color = XTextPrimary
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        color = XTextPrimary
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        color = XTextSecondary
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 10.sp,
        letterSpacing = 0.4.sp,
        color = XTextPrimary
    )
)

@Composable
fun VlcXPlayerTheme(
    oledDarkMode: Boolean = true,
    paletteId: String = "IRIS",
    content: @Composable () -> Unit
) {
    val palette = VeloPalette.resolve(paletteId)
    val colors = paletteColors(oledDarkMode, palette)
    val scheme = darkColorScheme(
        primary = palette.fill, onPrimary = Color.White,
        primaryContainer = palette.bright.copy(alpha = 0.14f), onPrimaryContainer = palette.bright,
        secondary = palette.secondary, onSecondary = OledBg,
        secondaryContainer = colors.surfaceElevated, onSecondaryContainer = palette.secondary,
        background = colors.bg, onBackground = XTextPrimary,
        surface = colors.surface, onSurface = XTextPrimary,
        surfaceContainer = colors.surface, surfaceContainerHigh = colors.surfaceElevated,
        surfaceVariant = colors.surfaceElevated, onSurfaceVariant = XTextSecondary,
        outline = colors.border, outlineVariant = colors.border, error = XRedDanger
    )
    CompositionLocalProvider(LocalXColors provides colors) {
        MaterialTheme(colorScheme = scheme, shapes = VeloShapes, typography = XPlayerTypography, content = content)
    }
}
