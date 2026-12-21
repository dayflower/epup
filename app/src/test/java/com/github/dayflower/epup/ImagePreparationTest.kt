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

    @Test fun bayerMatrixSizeChangesThePatternWithoutChangingTheCorrectionRange() {
        val expectedRows = mapOf(
            BayerSize.TWO to ".#.#.#.#",
            BayerSize.FOUR to "##.###.#",
            BayerSize.EIGHT to "######.#",
        )
        val size = profile.size
        val source = intArrayOf(0xff676767.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for ((matrix, row) in expectedRows) {
            val offsets = List(matrix.side * matrix.side) { matrix.offsetAt(it % matrix.side, it / matrix.side) }
            assertEquals(offsets.size, offsets.toSet().size)
            assertEquals(-45f, offsets.min(), 0f)
            assertEquals(45f, offsets.max(), 0f)

            val image = ImagePreparation.prepare(
                source, 1, 1, profile, palette, Resize.STRETCH, Reduction.BAYER, ReductionOptions(bayerSize = matrix),
            )
            val expectedInks = row.map { if (it == '#') Ink.BLACK else Ink.WHITE }
            assertEquals(matrix.label, expectedInks, image.pixels.subList(size, size + row.length))
        }
    }

    @Test fun diffusionFollowsTheSelectedScanDirection() {
        val source = intArrayOf(0xff808080.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        val patterns = ScanDirection.entries.associateWith { direction ->
            ImagePreparation.prepare(
                source, 1, 1, profile, palette, Resize.STRETCH, Reduction.FLOYD_STEINBERG,
                ReductionOptions(scanDirection = direction),
            ).pixels.chunked(profile.size)
        }
        val leftToRight = patterns.getValue(ScanDirection.LEFT_TO_RIGHT)
        val rightToLeft = patterns.getValue(ScanDirection.RIGHT_TO_LEFT)
        val serpentine = patterns.getValue(ScanDirection.SERPENTINE)
        assertEquals(leftToRight.map { it.reversed() }, rightToLeft)
        assertNotEquals(leftToRight, rightToLeft)
        assertNotEquals(leftToRight, serpentine)
        assertNotEquals(rightToLeft, serpentine)
    }

    @Test fun diffusionStrengthChangesTheAmountOfErrorPassedOn() {
        val source = intArrayOf(0xff808080.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        val nearest = ImagePreparation.prepare(source, 1, 1, profile, palette, Resize.STRETCH, Reduction.NEAREST)
        val outputs = listOf(0, 50, 100).map { strength ->
            ImagePreparation.prepare(
                source, 1, 1, profile, palette, Resize.STRETCH, Reduction.FLOYD_STEINBERG,
                ReductionOptions(diffusionStrength = strength),
            ).pixels
        }
        assertEquals(nearest.pixels, outputs[0])
        val whiteCounts = outputs.map { pixels -> pixels.count { it == Ink.WHITE } }
        assertTrue(whiteCounts[0] < whiteCounts[1] && whiteCounts[1] < whiteCounts[2])
    }

    @Test fun diffusionMethodsProduceTheirExpectedDotPatterns() {
        val expected = mapOf(
            Reduction.FLOYD_STEINBERG to listOf(".#.#.##.#.#.", "##.##.#.##.#", ".##.#.##.##.", ".#.##.#.#.#."),
            Reduction.JARVIS_JUDICE_NINKE to listOf(".##.###.##.#", ".##.##.##.#.", ".#.#..##.##.", "#.###.#.##.#"),
            Reduction.STUCKI to listOf(".##.#.#.##.#", "##.###.#.##.", ".##.#.##.#.#", "#.#.##.##.##"),
            Reduction.ATKINSON to listOf("#.####..##.#", "#.##.###.##.", "##.#..##.###", "##.###.##..#"),
        )
        val size = profile.size
        val height = 4
        val top = (size - height) / 2
        val source = IntArray(size * height) { 0xff717171.toInt() }
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for ((method, rows) in expected) {
            val image = ImagePreparation.prepare(source, size, height, profile, palette, Resize.FIT, method)
            rows.forEachIndexed { y, row ->
                val start = (top + y) * size
                val expectedInks = row.map { if (it == '#') Ink.BLACK else Ink.WHITE }
                assertEquals("${method.label}, row $y", expectedInks, image.pixels.subList(start, start + row.length))
            }
        }
    }

    @Test fun diffusionAvoidsRedLinesAtGrayImageEdges() {
        val methods = listOf(Reduction.FLOYD_STEINBERG, Reduction.JARVIS_JUDICE_NINKE, Reduction.STUCKI, Reduction.ATKINSON)
        val size = profile.size
        for (method in methods) {
            val image = ImagePreparation.prepare(
                intArrayOf(0xff808080.toInt()), 1, 1, profile, profile.fallback.keys, Resize.STRETCH, method,
            )
            val redAcrossTop = image.pixels.take(size).count { it == Ink.RED }
            val redDownLeft = (0 until size).count { image.pixels[it * size] == Ink.RED }
            assertTrue("${method.label}: $redAcrossTop red pixels across the top", redAcrossTop < size / 3)
            assertTrue("${method.label}: $redDownLeft red pixels down the left", redDownLeft < size / 3)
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
