package com.github.dayflower.epup

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Properties

class ImagePreparationTest {
    private val profile = Profile.FOUR

    @Test fun resizesToFullNativeDimensionsAndKeepsFitPaddingWhite() {
        val row = listOf(Ink.BLACK, Ink.RED, Ink.YELLOW, Ink.BLACK)
        val source = (row + row).map(profile::argb).toIntArray()
        val output = Resize.entries.associateWith {
            ImagePreparation.prepare(source, 4, 2, profile, profile.fallback.keys, it, Reduction.NEAREST)
        }
        assertTrue(output.values.all { it.pixels.size == 40_000 })
        assertEquals(Ink.RED, output.getValue(Resize.CROP).pixels[0])
        assertEquals(Ink.YELLOW, output.getValue(Resize.CROP).pixels[150])
        assertEquals(Ink.BLACK, output.getValue(Resize.STRETCH).pixels[0])
        val fit = output.getValue(Resize.FIT).pixels
        assertTrue(fit.take(10_000).all { it == Ink.WHITE })
        assertEquals(Ink.BLACK, fit[10_000])
        assertTrue(fit.drop(30_000).all { it == Ink.WHITE })
    }

    @Test fun dithersAndRendersUsingTheTargetPanelsRed() {
        assertNotEquals(Profile.FOUR.argb(Ink.RED), Profile.SIX.argb(Ink.RED))
        for (target in Profile.entries) {
            val red = target.argb(Ink.RED)
            assertNotEquals(0xffff0000.toInt(), red)
            for (method in Reduction.entries) {
                val image = ImagePreparation.prepare(
                    intArrayOf(red), 1, 1, target, target.fallback.keys, Resize.STRETCH, method,
                )
                assertEquals(setOf(Ink.RED), image.colors)
                assertTrue(image.rgbPixels().all { it == red })
            }
        }
        val mutedRed = ImagePreparation.prepare(
            intArrayOf(0xff7f6660.toInt()), 1, 1, profile, profile.fallback.keys, Resize.STRETCH,
            Reduction.NEAREST,
        )
        assertEquals(setOf(Ink.RED), mutedRed.colors)
    }

    @Test fun compositesTransparencyBeforeReductionAndUsesOnlyPaletteColors() {
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for (method in Reduction.entries) {
            val transparent = ImagePreparation.prepare(intArrayOf(0x00ff0000), 1, 1, profile,
                palette, Resize.STRETCH, method)
            assertEquals(setOf(Ink.WHITE), transparent.colors)
            val gray = ImagePreparation.prepare(intArrayOf(0xff777777.toInt(), 0xff777777.toInt()),
                2, 1, profile, palette, Resize.FIT, method)
            assertTrue(gray.pixels.take(10_000).all { it == Ink.WHITE })
            assertTrue(gray.pixels.drop(30_000).all { it == Ink.WHITE })
            val content = gray.pixels.subList(10_000, 30_000).toSet()
            assertEquals(if (method == Reduction.NEAREST) setOf(Ink.BLACK) else palette, content)
        }
    }

    @Test fun logicalColorsRoundTripThroughSavedRgbAndMetadata() {
        val pixels = List(57_600) { Ink.entries[it % Ink.entries.size] }
        val image = PreparedImage(Profile.SIX, pixels)
        val output = ByteArrayOutputStream()
        Gallery.metadata(image).store(output, null)
        val metadata = Properties().apply { load(ByteArrayInputStream(output.toByteArray())) }
        val restored = PreparedImage.fromRgb(image.profile, image.rgbPixels(), Gallery.storedColors(metadata, image.profile))
        assertEquals(pixels, restored.pixels)
        assertThrows(IllegalArgumentException::class.java) { Gallery.storedColors(metadata, Profile.FOUR) }
    }
}
