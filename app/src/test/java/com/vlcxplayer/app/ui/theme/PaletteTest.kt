package com.vlcxplayer.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class PaletteTest {
    @Test fun fallbackAndRoundTrip() {
        assertEquals(VeloPalette.IRIS, VeloPalette.resolve(null))
        assertEquals(VeloPalette.IRIS, VeloPalette.resolve("unknown"))
        VeloPalette.entries.forEach { assertEquals(it, VeloPalette.resolve(it.name)) }
    }

    @Test fun oledAndTintedSurfaces() {
        VeloPalette.entries.forEach {
            assertEquals(Color.Black, paletteColors(true, it).bg)
            assertNotEquals(Color.Black, paletteColors(false, it).bg)
        }
        assertEquals(VeloPalette.entries.size, VeloPalette.entries.map { paletteColors(false, it).surface }.distinct().size)
    }

    @Test fun accentContrast() {
        VeloPalette.entries.forEach { palette ->
            assertTrue(palette.label, 1.05f / (palette.fill.luminance() + 0.05f) >= 4.5f)
            for (oled in listOf(true, false)) {
                val colors = paletteColors(oled, palette)
                for (text in listOf(palette.bright, palette.secondary)) {
                    assertTrue(palette.label, (text.luminance() + 0.05f) / (colors.surfaceElevated.luminance() + 0.05f) >= 4.5f)
                }
            }
        }
    }
}
