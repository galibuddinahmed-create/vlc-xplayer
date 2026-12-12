package com.vlcxplayer.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

// Velo 2026 — OLED Obsidian + Electric Indigo + Ice Mint palette
val OledBg = Color(0xFF000000)
val OledSurface = Color(0xFF0B0C11)
val OledSurfaceElevated = Color(0xFF13151E)
val OledBorder = Color(0xFF1E2130)

// Soft Slate Dark (optional non-OLED mode in Settings)
val XBgDark = Color(0xFF0B0D14)
val XSurfaceDark = Color(0xFF131622)
val XSurfaceElevated = Color(0xFF1C2031)
val XSurfaceHighlight = Color(0xFF282D42)

enum class VeloPalette(val label: String, val fill: Color, val bright: Color, val secondary: Color) {
    IRIS("Iris", Color(0xFF6854D9), Color(0xFFB5AAFF), Color(0xFF56DDC6)),
    OCEAN("Ocean", Color(0xFF2267BA), Color(0xFF8AC5FF), Color(0xFF70E1F5)),
    JADE("Jade", Color(0xFF087765), Color(0xFF60DEC1), Color(0xFFB8E892)),
    AMBER("Amber", Color(0xFFA65210), Color(0xFFFFBD72), Color(0xFFFFDF94)),
    ROSE("Rose", Color(0xFFB33969), Color(0xFFFF9EC3), Color(0xFFFFBD9F));

    companion object {
        fun resolve(id: String?) = entries.firstOrNull { it.name == id } ?: IRIS
    }
}

val AccentFill: Color @Composable get() = MaterialTheme.colorScheme.primary
val AccentText: Color @Composable get() = MaterialTheme.colorScheme.onPrimaryContainer
val AccentTint: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer
val SecondaryAccent: Color @Composable get() = MaterialTheme.colorScheme.secondary
val XGreenSuccess = Color(0xFF34D399)
val XRedDanger = Color(0xFFFB7185)

val XTextPrimary = Color(0xFFF6F7FB)
val XTextSecondary = Color(0xFF949CB0)
val XTextMuted = Color(0xFF9099AC)

val XBadgeBg = Color(0xB8090A0F)
val XHudScrim = Color(0xCC0A0C12)
val XGlassPill = Color(0xA612141E)
val XGlassBorder = Color(0x26FFFFFF)
