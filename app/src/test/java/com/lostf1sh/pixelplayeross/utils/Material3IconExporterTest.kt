package com.lostf1sh.pixelplayeross.utils

import androidx.compose.ui.graphics.Color
import com.lostf1sh.pixelplayeross.ui.theme.DarkColorScheme
import com.lostf1sh.pixelplayeross.ui.theme.LightColorScheme
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Material3IconExporterTest {

    @Test
    fun `calculateGlyphBounds centers default 1024px icon symmetrically`() {
        val bounds = calculateGlyphBounds(DEFAULT_ICON_EXPORT_SIZE_PX, DEFAULT_ICON_INSET_FRACTION)

        assertEquals(195, bounds.left)
        assertEquals(195, bounds.top)
        assertEquals(829, bounds.right)
        assertEquals(829, bounds.bottom)
        assertEquals(bounds.width, bounds.height)
        assertEquals(DEFAULT_ICON_EXPORT_SIZE_PX - bounds.right, bounds.left)
    }

    @Test
    fun `calculateGlyphBounds clamps extreme insets safely`() {
        val zeroInset = calculateGlyphBounds(512, -0.5f)
        assertEquals(GlyphBounds(0, 0, 512, 512), zeroInset)

        val largeInset = calculateGlyphBounds(512, 0.9f)
        assertTrue(largeInset.width > 0)
        assertTrue(largeInset.height > 0)
        assertEquals(largeInset.left, 512 - largeInset.right)
    }

    @Test
    fun `calculateGlyphBounds rejects non-positive sizes`() {
        assertThrows(IllegalArgumentException::class.java) {
            calculateGlyphBounds(0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            calculateGlyphBounds(-128)
        }
    }

    @Test
    fun `calculateCornerRadiusPx matches each export shape`() {
        assertEquals(0f, calculateCornerRadiusPx(1024, IconExportShape.SQUARE))
        assertEquals(
            1024f * ROUNDED_ICON_CORNER_FRACTION,
            calculateCornerRadiusPx(1024, IconExportShape.ROUNDED),
        )
        assertEquals(512f, calculateCornerRadiusPx(1024, IconExportShape.CIRCLE))
    }

    @Test
    fun `resolveIconColors returns opaque colors for every palette in light and dark themes`() {
        val schemes = listOf(LightColorScheme, DarkColorScheme)
        for (scheme in schemes) {
            for (palette in IconExportPalette.entries) {
                val resolved = resolveIconColors(scheme, palette)
                assertEquals(
                    1f,
                    resolved.background.alpha,
                    1e-4f,
                    "Expected opaque background for $palette",
                )
                assertEquals(
                    1f,
                    resolved.foreground.alpha,
                    1e-4f,
                    "Expected opaque foreground for $palette",
                )
            }
        }
    }

    @Test
    fun `resolveIconColors defaults primary container palette to About screen colors`() {
        val resolvedDark = resolveIconColors(DarkColorScheme, IconExportPalette.PRIMARY_CONTAINER)
        assertEquals(DarkColorScheme.primaryContainer, resolvedDark.background)
        assertEquals(DarkColorScheme.onPrimaryContainer, resolvedDark.foreground)

        val resolvedLight = resolveIconColors(LightColorScheme, IconExportPalette.PRIMARY_CONTAINER)
        assertEquals(LightColorScheme.primaryContainer, resolvedLight.background)
        assertEquals(LightColorScheme.onPrimaryContainer, resolvedLight.foreground)
    }

    @Test
    fun `resolveIconColors composites translucent secondaryContainer over surface`() {
        val translucentScheme = LightColorScheme.copy(
            surface = Color.White,
            secondaryContainer = Color(0xFF0000FF).copy(alpha = 0.5f),
            onSecondaryContainer = Color(0xFF0000FF).copy(alpha = 0.8f),
        )

        val resolved = resolveIconColors(translucentScheme, IconExportPalette.SECONDARY_CONTAINER)
        assertEquals(1f, resolved.background.alpha, 1e-4f)
        assertEquals(1f, resolved.foreground.alpha, 1e-4f)
        assertTrue(resolved.background.red > 0.4f)
        assertTrue(resolved.background.blue > 0.9f)
    }

    @Test
    fun `buildIconExportFileName formats deterministic safe png names`() {
        // 2026-12-07T17:30:00Z
        val timestampMs = 1796664600000L
        val fileName = buildIconExportFileName(
            shape = IconExportShape.SQUARE,
            palette = IconExportPalette.PRIMARY_CONTAINER,
            timestampMs = timestampMs,
        )

        assertEquals("pixelplayer_icon_primary_container_square_20261207_173000.png", fileName)
        assertTrue(fileName.matches(Regex("^[a-z0-9_]+\\.png$")))
    }
}
