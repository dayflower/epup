package com.github.dayflower.epup

import kotlin.math.floor
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class Resize(val label: String) {
    CROP("Center crop"), STRETCH("Stretch"), FIT("Fit with white padding"),
}

internal enum class Reduction(val label: String) {
    NEAREST("Nearest color"), FLOYD_STEINBERG("Floyd–Steinberg"), BAYER("Bayer ordered"),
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
    private val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    fun prepare(
        source: IntArray,
        width: Int,
        height: Int,
        profile: Profile,
        palette: Set<Ink>,
        resize: Resize,
        reduction: Reduction,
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
        val errors = if (reduction == Reduction.FLOYD_STEINBERG) FloatArray(size * size * 3) else null
        val channels = floatArrayOf(0f, 0f, 0f)
        val candidates = Ink.entries.filter { it in palette }.map { it to profile.argb(it) }

        for (y in contentTop until contentBottom) {
            for (x in contentLeft until contentRight) {
                val index = y * size + x
                val threshold = if (reduction == Reduction.BAYER) {
                    (bayer[(y % 4) * 4 + x % 4] - 7.5f) * 6f
                } else 0f
                for (channel in 0..2) {
                    channels[channel] = (component(intermediate[index], channel) + threshold +
                        (errors?.get(index * 3 + channel) ?: 0f)).coerceIn(0f, 255f)
                }
                val (ink, argb) = candidates.minBy { (_, candidateArgb) ->
                    var distance = 0f
                    for (channel in 0..2) {
                        val delta = channels[channel] - component(candidateArgb, channel)
                        distance += delta * delta
                    }
                    distance
                }
                output[index] = ink
                if (errors != null) {
                    fun diffuse(dx: Int, dy: Int, weight: Float) {
                        val nextX = x + dx
                        val nextY = y + dy
                        if (nextX !in contentLeft until contentRight || nextY >= contentBottom) return
                        val next = (nextY * size + nextX) * 3
                        for (channel in 0..2) {
                            errors[next + channel] += (channels[channel] - component(argb, channel)) * weight
                        }
                    }
                    diffuse(1, 0, 7f / 16)
                    diffuse(-1, 1, 3f / 16)
                    diffuse(0, 1, 5f / 16)
                    diffuse(1, 1, 1f / 16)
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
