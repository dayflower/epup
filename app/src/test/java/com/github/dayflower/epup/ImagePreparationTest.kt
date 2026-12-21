package com.github.dayflower.epup

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Properties

class ImagePreparationTest {
    private val profile = Profile.FOUR

    @Test fun resizesToFullNativeDimensionsAndKeepsFitPaddingWhite() {
        val source = intArrayOf(
            Ink.BLACK.argb, Ink.RED.argb, Ink.YELLOW.argb, Ink.BLACK.argb,
            Ink.BLACK.argb, Ink.RED.argb, Ink.YELLOW.argb, Ink.BLACK.argb,
        )
        val output = Resize.entries.associateWith {
            ImagePreparation.prepare(source, 4, 2, profile, profile.fallback.keys, it, Reduction.NEAREST)
        }
        assertTrue(output.values.all { it.pixels.size == 40_000 })
        assertEquals(Ink.RED, output.getValue(Resize.CROP).pixels[0])
        assertEquals(Ink.YELLOW, output.getValue(Resize.CROP).pixels[199])
        assertEquals(Ink.BLACK, output.getValue(Resize.STRETCH).pixels[0])
        val fit = output.getValue(Resize.FIT).pixels
        assertTrue(fit.take(10_000).all { it == Ink.WHITE })
        assertEquals(Ink.BLACK, fit[10_000])
        assertTrue(fit.drop(30_000).all { it == Ink.WHITE })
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
