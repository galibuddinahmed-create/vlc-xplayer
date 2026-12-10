package com.vlcxplayer.app.ui.theme

import androidx.compose.material3.MaterialTheme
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

private val OledColorScheme = darkColorScheme(
    primary = XOrange,
    onPrimary = Color.White,
    primaryContainer = XOrangeGlow,
    onPrimaryContainer = XOrangeBright,
    secondary = XCyanAccent,
    onSecondary = OledBg,
    background = OledBg,
    onBackground = XTextPrimary,
    surface = OledSurface,
    onSurface = XTextPrimary,
    surfaceVariant = OledSurfaceElevated,
    onSurfaceVariant = XTextSecondary,
    outline = OledBorder,
    error = XRedDanger
)

private val ClassicDarkColorScheme = darkColorScheme(
    primary = XOrange,
    onPrimary = Color.White,
    primaryContainer = XOrangeGlow,
    onPrimaryContainer = XOrangeBright,
    secondary = XCyanAccent,
    onSecondary = XBgDark,
    background = XBgDark,
    onBackground = XTextPrimary,
    surface = XSurfaceDark,
    onSurface = XTextPrimary,
    surfaceVariant = XSurfaceElevated,
    onSurfaceVariant = XTextSecondary,
    outline = XSurfaceHighlight,
    error = XRedDanger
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
    content: @Composable () -> Unit
) {
    val xColors = if (oledDarkMode) {
        XPlayerColors(
            bg = OledBg,
            surface = OledSurface,
            surfaceElevated = OledSurfaceElevated,
            border = OledBorder,
            isOled = true
        )
    } else {
        XPlayerColors(
            bg = XBgDark,
            surface = XSurfaceDark,
            surfaceElevated = XSurfaceElevated,
            border = XSurfaceHighlight,
            isOled = false
        )
    }

    CompositionLocalProvider(LocalXColors provides xColors) {
        MaterialTheme(
            colorScheme = if (oledDarkMode) OledColorScheme else ClassicDarkColorScheme,
            typography = XPlayerTypography,
            content = content
        )
    }
}
