package com.github.dayflower.epup

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class Resize(val label: String) {
    CROP("Center crop"), STRETCH("Stretch"), FIT("Fit with white padding"),
}

internal enum class Reduction(val label: String) {
    NEAREST("Nearest color"),
    FLOYD_STEINBERG("Floyd–Steinberg"),
    BAYER("Bayer ordered"),
    JARVIS_JUDICE_NINKE("Jarvis–Judice–Ninke"),
    STUCKI("Stucki"),
    ATKINSON("Atkinson"),
}

internal enum class BayerSize(val side: Int) {
    TWO(2), FOUR(4), EIGHT(8);

    val label get() = "$side × $side"
    private val offsets = bayerRanks(side).let { ranks ->
        val maxRank = ranks.lastIndex
        FloatArray(ranks.size) { (2 * ranks[it] - maxRank) * 45f / maxRank }
    }

    fun offsetAt(x: Int, y: Int) = offsets[(y % side) * side + x % side]
}

internal enum class ScanDirection(val label: String) {
    LEFT_TO_RIGHT("Left to right"),
    RIGHT_TO_LEFT("Right to left"),
    SERPENTINE("Alternating (serpentine)");

    fun step(row: Int) = when (this) {
        LEFT_TO_RIGHT -> 1
        RIGHT_TO_LEFT -> -1
        SERPENTINE -> if (row % 2 == 0) 1 else -1
    }
}

internal data class ReductionOptions(
    val bayerSize: BayerSize = BayerSize.FOUR,
    val scanDirection: ScanDirection = ScanDirection.LEFT_TO_RIGHT,
    val diffusionStrength: Int = 100,
) {
    init {
        require(diffusionStrength in 0..100)
    }
}

private fun bayerRanks(side: Int): IntArray {
    if (side == 1) return intArrayOf(0)
    val half = side / 2
    val smaller = bayerRanks(half)
    val quadrantOffsets = intArrayOf(0, 2, 3, 1)
    return IntArray(side * side) { index ->
        val x = index % side
        val y = index / side
        4 * smaller[(y % half) * half + x % half] + quadrantOffsets[(y / half) * 2 + x / half]
    }
}

internal class PreparedImage(val profile: Profile, val pixels: List<Ink>) {
    init {
        require(pixels.size == profile.size * profile.size)
        require(pixels.all { it in profile.fallback })
    }

    val colors get() = pixels.toSet()
    fun rgbPixels() = IntArray(pixels.size) { profile.argb(pixels[it]) }

    companion object {
        fun fromRgb(profile: Profile, pixels: IntArray, colors: Map<Int, Ink>) =
            PreparedImage(profile, pixels.map {
                requireNotNull(colors[it]) { "The saved PNG contains an unmapped color." }
            })
    }
}

internal object ImagePreparation {
    private data class DiffusionTap(val dx: Int, val dy: Int, val weight: Float)
    private const val DIFFUSION_MARGIN = 16

    private val diffusionKernels = mapOf(
        Reduction.FLOYD_STEINBERG to diffusionKernel(16,
            intArrayOf(0, 0, 7),
            intArrayOf(3, 5, 1),
        ),
        Reduction.JARVIS_JUDICE_NINKE to diffusionKernel(48,
            intArrayOf(0, 0, 0, 7, 5),
            intArrayOf(3, 5, 7, 5, 3),
            intArrayOf(1, 3, 5, 3, 1),
        ),
        Reduction.STUCKI to diffusionKernel(42,
            intArrayOf(0, 0, 0, 8, 4),
            intArrayOf(2, 4, 8, 4, 2),
            intArrayOf(1, 2, 4, 2, 1),
        ),
        Reduction.ATKINSON to diffusionKernel(8,
            intArrayOf(0, 0, 0, 1, 1),
            intArrayOf(0, 1, 1, 1, 0),
            intArrayOf(0, 0, 1, 0, 0),
        ),
    )

    fun usesErrorDiffusion(reduction: Reduction) = reduction in diffusionKernels

    // The center column of the first row marks the current pixel.
    private fun diffusionKernel(divisor: Int, vararg rows: IntArray): List<DiffusionTap> = buildList {
        for ((dy, row) in rows.withIndex()) {
            for ((column, numerator) in row.withIndex()) {
                if (numerator != 0) add(DiffusionTap(column - row.size / 2, dy, numerator.toFloat() / divisor))
            }
        }
    }

    fun prepare(
        source: IntArray,
        width: Int,
        height: Int,
        profile: Profile,
        palette: Set<Ink>,
        resize: Resize,
        reduction: Reduction,
        options: ReductionOptions = ReductionOptions(),
    ): PreparedImage {
        require(width > 0 && height > 0 && source.size == width * height)
        require(Ink.WHITE in palette && profile.fallback.keys.containsAll(palette))
        val size = profile.size
        val scaleX = size.toDouble() / width
        val scaleY = size.toDouble() / height
        val scale = if (resize == Resize.FIT) min(scaleX, scaleY) else max(scaleX, scaleY)
        val scaledWidth = if (resize == Resize.STRETCH) size else (width * scale).roundToInt().coerceAtLeast(1)
        val scaledHeight = if (resize == Resize.STRETCH) size else (height * scale).roundToInt().coerceAtLeast(1)
        val left = Math.floorDiv(size - scaledWidth, 2)
        val top = Math.floorDiv(size - scaledHeight, 2)
        val contentLeft = max(0, left)
        val contentTop = max(0, top)
        val contentRight = min(size, left + scaledWidth)
        val contentBottom = min(size, top + scaledHeight)
        val intermediate = IntArray(size * size)
        for (y in contentTop until contentBottom) {
            for (x in contentLeft until contentRight) {
                val sx = ((x - left + 0.5) * width / scaledWidth - 0.5).coerceIn(0.0, width - 1.0)
                val sy = ((y - top + 0.5) * height / scaledHeight - 0.5).coerceIn(0.0, height - 1.0)
                intermediate[y * size + x] = sample(source, width, height, sx, sy)
            }
        }

        val output = MutableList(size * size) { Ink.WHITE }
        val bayer = options.bayerSize.takeIf { reduction == Reduction.BAYER }
        val kernel = diffusionKernels[reduction].orEmpty().map { tap ->
            tap.copy(weight = tap.weight * (options.diffusionStrength / 100f))
        }
        // Extend edge pixels so diffusion can settle before it reaches the visible image.
        val margin = if (kernel.isNotEmpty() && options.diffusionStrength != 0) DIFFUSION_MARGIN else 0
        val scanLeft = contentLeft - margin
        val scanTop = contentTop - margin
        val scanRight = contentRight + margin
        val scanWidth = scanRight - scanLeft
        val errors = if (margin > 0) FloatArray(scanWidth * (contentBottom - scanTop) * 3) else null
        val channels = floatArrayOf(0f, 0f, 0f)
        val candidates = Ink.entries.filter { it in palette }.map { it to profile.argb(it) }

        for (y in scanTop until contentBottom) {
            val sourceY = y.coerceAtLeast(contentTop)
            val errorRow = (y - scanTop) * scanWidth
            val step = if (errors == null) 1 else options.scanDirection.step(y - contentTop)
            val columns = if (step > 0) scanLeft until scanRight else scanRight - 1 downTo scanLeft
            for (x in columns) {
                val sourceX = x.coerceIn(contentLeft, contentRight - 1)
                val index = sourceY * size + sourceX
                val errorIndex = (errorRow + x - scanLeft) * 3
                val threshold = bayer?.offsetAt(x, y) ?: 0f
                for (channel in 0..2) {
                    channels[channel] = (component(intermediate[index], channel) + threshold +
                        (errors?.get(errorIndex + channel) ?: 0f)).coerceIn(0f, 255f)
                }
                val (ink, argb) = candidates.minBy { (_, candidateArgb) ->
                    var distance = 0f
                    for (channel in 0..2) {
                        val delta = channels[channel] - component(candidateArgb, channel)
                        distance += delta * delta
                    }
                    distance
                }
                if (x == sourceX && y == sourceY) output[index] = ink
                if (errors != null) {
                    for ((dx, dy, weight) in kernel) {
                        val nextX = x + dx * step
                        val nextY = y + dy
                        if (nextX !in scanLeft until scanRight || nextY >= contentBottom) continue
                        val next = (errorRow + dy * scanWidth + nextX - scanLeft) * 3
                        for (channel in 0..2) {
                            errors[next + channel] += (channels[channel] - component(argb, channel)) * weight
                        }
                    }
                }
            }
        }
        return PreparedImage(profile, output)
    }

    private fun component(argb: Int, channel: Int) = (argb ushr (16 - channel * 8)) and 0xff

    private fun sample(source: IntArray, width: Int, height: Int, x: Double, y: Double): Int {
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val x1 = min(x0 + 1, width - 1)
        val y1 = min(y0 + 1, height - 1)
        val topLeft = source[y0 * width + x0]
        val topRight = source[y0 * width + x1]
        val bottomLeft = source[y1 * width + x0]
        val bottomRight = source[y1 * width + x1]
        val dx = x - x0
        val dy = y - y0
        var result = 0xff000000.toInt()
        for (channel in 0..2) {
            fun overWhite(pixel: Int): Double {
                val alpha = (pixel ushr 24) / 255.0
                return 255 + (component(pixel, channel) - 255) * alpha
            }
            val top = overWhite(topLeft) * (1 - dx) + overWhite(topRight) * dx
            val bottom = overWhite(bottomLeft) * (1 - dx) + overWhite(bottomRight) * dx
            result = result or ((top * (1 - dy) + bottom * dy).roundToInt() shl (16 - channel * 8))
        }
        return result
    }
}
