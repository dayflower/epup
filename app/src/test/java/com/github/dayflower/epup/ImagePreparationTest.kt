package com.github.dayflower.epup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Properties

class ImagePreparationTest {
    private val profile = Profile.FOUR

    @Test fun resizesToFullNativeDimensionsAndKeepsFitPaddingWhite() {
        val row = listOf(Ink.BLACK, Ink.RED, Ink.YELLOW, Ink.BLACK)
        val source = (row + row).map(profile::argb).toIntArray()
        val output =
            Resize.entries.associateWith {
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
                val image =
                    ImagePreparation.prepare(
                        intArrayOf(red),
                        1,
                        1,
                        target,
                        target.fallback.keys,
                        Resize.STRETCH,
                        method,
                    )
                assertEquals(setOf(Ink.RED), image.colors)
                assertTrue(image.rgbPixels().all { it == red })
            }
        }
        val mutedRed =
            ImagePreparation.prepare(
                intArrayOf(0xff7f6660.toInt()),
                1,
                1,
                profile,
                profile.fallback.keys,
                Resize.STRETCH,
                Reduction.NEAREST,
            )
        assertEquals(setOf(Ink.RED), mutedRed.colors)
    }

    @Test fun cropPositionAndZoomDetermineThePixelsInBothDisplayProfiles() {
        val width = 12
        val height = 6
        val centered = CropRegion.centered(width, height)
        val moved = centered.move(3.0, 0.0, width, height)
        val zoomed = moved.zoom(3.0, 1.0, 0.5, width, height)
        assertEquals(6.0, moved.left, 0.0)
        assertEquals(0.0, moved.top, 0.0)
        assertEquals(10.0, zoomed.left, 0.0)
        assertEquals(2.0, zoomed.top, 0.0)
        assertEquals(2.0, zoomed.side, 0.0)
        assertEquals(1.0, zoomed.zoom(100.0, 0.5, 0.5, width, height).side, 0.0)
        assertEquals(48.0, zoomed.zoom(0.01, 0.5, 0.5, width, height).side, 0.0)

        for (target in Profile.entries) {
            val source =
                IntArray(width * height) {
                    target.argb(if (it % width >= 9) Ink.BLACK else Ink.WHITE)
                }

            fun prepare(
                resize: Resize,
                crop: CropRegion? = null,
            ) = ImagePreparation.prepare(
                source,
                width,
                height,
                target,
                setOf(Ink.BLACK, Ink.WHITE),
                resize,
                Reduction.NEAREST,
                crop = crop,
            )
            assertEquals(setOf(Ink.WHITE), prepare(Resize.CROP).colors)
            assertEquals(setOf(Ink.BLACK, Ink.WHITE), prepare(Resize.ADJUST, moved).colors)
            assertEquals(setOf(Ink.BLACK), prepare(Resize.ADJUST, zoomed).colors)
            assertEquals(prepare(Resize.FIT).pixels, prepare(Resize.ADJUST, CropRegion.fit(width, height)).pixels)
            for (mode in listOf(Resize.CROP, Resize.FIT, Resize.STRETCH)) {
                assertEquals(prepare(mode).pixels, prepare(mode, zoomed).pixels)
            }
        }
    }

    @Test fun zoomingOutAndPanningAddsWhitePaddingWithoutDitheringIt() {
        val width = 12
        val height = 6
        val centered = CropRegion.centered(width, height)
        val crop = centered.zoom(0.25, 0.5, 0.5, width, height).move(3.0, 3.0, width, height)
        assertEquals(24.0, crop.side, 0.0)
        for (target in Profile.entries) {
            val source = IntArray(width * height) { target.argb(Ink.BLACK) }
            val palette = setOf(Ink.BLACK, Ink.WHITE)
            val size = target.size
            val expected =
                List(size * size) { index ->
                    val x = index % size
                    val y = index / size
                    if (x in size / 8 until size * 5 / 8 && y in size / 4 until size / 2) Ink.BLACK else Ink.WHITE
                }
            for (method in Reduction.entries) {
                val image =
                    ImagePreparation.prepare(
                        source,
                        width,
                        height,
                        target,
                        palette,
                        Resize.ADJUST,
                        method,
                        crop = crop,
                    )
                assertEquals(expected, image.pixels)
            }
        }
    }

    @Test fun compositesTransparencyBeforeReductionAndUsesOnlyPaletteColors() {
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        for (method in Reduction.entries) {
            val transparent =
                ImagePreparation.prepare(
                    intArrayOf(0x00ff0000),
                    1,
                    1,
                    profile,
                    palette,
                    Resize.STRETCH,
                    method,
                )
            assertEquals(setOf(Ink.WHITE), transparent.colors)
            val gray =
                ImagePreparation.prepare(
                    intArrayOf(0xff777777.toInt(), 0xff777777.toInt()),
                    2,
                    1,
                    profile,
                    palette,
                    Resize.FIT,
                    method,
                )
            assertTrue(gray.pixels.take(10_000).all { it == Ink.WHITE })
            assertTrue(gray.pixels.drop(30_000).all { it == Ink.WHITE })
            val content = gray.pixels.subList(10_000, 30_000).toSet()
            assertEquals(if (method == Reduction.NEAREST) setOf(Ink.BLACK) else palette, content)
        }
    }

    @Test fun bayerMatrixSizeChangesThePatternWithoutChangingTheCorrectionRange() {
        val expectedRows =
            mapOf(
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

            val image =
                ImagePreparation.prepare(
                    source,
                    1,
                    1,
                    profile,
                    palette,
                    Resize.STRETCH,
                    Reduction.BAYER,
                    ReductionOptions(bayerSize = matrix),
                )
            val expectedInks = row.map { if (it == '#') Ink.BLACK else Ink.WHITE }
            assertEquals(matrix.label, expectedInks, image.pixels.subList(size, size + row.length))
        }
    }

    @Test fun diffusionFollowsTheSelectedScanDirection() {
        val source = intArrayOf(0xff808080.toInt())
        val palette = setOf(Ink.BLACK, Ink.WHITE)
        val patterns =
            ScanDirection.entries.associateWith { direction ->
                ImagePreparation
                    .prepare(
                        source,
                        1,
                        1,
                        profile,
                        palette,
                        Resize.STRETCH,
                        Reduction.FLOYD_STEINBERG,
                        ReductionOptions(scanDirection = direction),
                    ).pixels
                    .chunked(profile.size)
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
        val outputs =
            listOf(0, 50, 100).map { strength ->
                ImagePreparation
                    .prepare(
                        source,
                        1,
                        1,
                        profile,
                        palette,
                        Resize.STRETCH,
                        Reduction.FLOYD_STEINBERG,
                        ReductionOptions(diffusionStrength = strength),
                    ).pixels
            }
        assertEquals(nearest.pixels, outputs[0])
        val whiteCounts = outputs.map { pixels -> pixels.count { it == Ink.WHITE } }
        assertTrue(whiteCounts[0] < whiteCounts[1] && whiteCounts[1] < whiteCounts[2])
    }

    @Test fun diffusionMethodsProduceTheirExpectedDotPatterns() {
        val expected =
            mapOf(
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
            val image =
                ImagePreparation.prepare(
                    intArrayOf(0xff808080.toInt()),
                    1,
                    1,
                    profile,
                    profile.fallback.keys,
                    Resize.STRETCH,
                    method,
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
