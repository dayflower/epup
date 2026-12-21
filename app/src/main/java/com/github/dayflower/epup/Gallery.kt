package com.github.dayflower.epup

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.util.Properties
import java.util.UUID

internal fun PreparedImage.bitmap(): Bitmap =
    Bitmap.createBitmap(rgbPixels(), profile.size, profile.size, Bitmap.Config.ARGB_8888)

internal data class GalleryEntry(val directory: File, val savedAt: Long) {
    val png get() = File(directory, "image.png")
}

internal class Gallery(private val root: File) {
    fun list(profile: Profile): List<GalleryEntry> =
        directory(profile).listFiles().orEmpty()
            .filter {
                it.isDirectory && !it.name.startsWith(".") &&
                    File(it, "image.png").isFile && File(it, "image.properties").isFile
            }
            .map { GalleryEntry(it, it.lastModified()) }
            .sortedByDescending { it.savedAt }

    fun save(image: PreparedImage): GalleryEntry {
        val parent = directory(image.profile)
        val id = UUID.randomUUID().toString()
        val staging = File(parent, ".$id")
        val target = File(parent, id)
        check(staging.mkdirs()) { "Could not create the gallery entry." }
        try {
            val bitmap = image.bitmap()
            try {
                File(staging, "image.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "Could not save the PNG." }
                    it.fd.sync()
                }
            } finally {
                bitmap.recycle()
            }
            File(staging, "image.properties").outputStream().use {
                metadata(image).store(it, null)
                it.fd.sync()
            }
            check(staging.renameTo(target)) { "Could not publish the gallery entry." }
            return GalleryEntry(target, target.lastModified())
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    private fun directory(profile: Profile) = File(root, profile.name)

    fun delete(entry: GalleryEntry): Boolean {
        val deleted = File(entry.directory.parentFile, ".deleted-${entry.directory.name}")
        if (!entry.directory.renameTo(deleted)) return !entry.directory.exists()
        deleted.deleteRecursively()
        return true
    }

    fun load(entry: GalleryEntry, profile: Profile): PreparedImage {
        val properties = Properties().apply {
            File(entry.directory, "image.properties").inputStream().use(::load)
        }
        val colors = storedColors(properties, profile)
        val bitmap = requireNotNull(BitmapFactory.decodeFile(entry.png.path))
        try {
            require(bitmap.width == profile.size && bitmap.height == profile.size)
            val pixels = IntArray(profile.size * profile.size)
            bitmap.getPixels(pixels, 0, profile.size, 0, 0, profile.size, profile.size)
            return PreparedImage.fromRgb(profile, pixels, colors)
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        fun metadata(image: PreparedImage) = Properties().apply {
            setProperty("version", "1")
            setProperty("profile", image.profile.name)
            image.colors.forEach { setProperty("rgb.%06x".format(image.profile.argb(it) and 0xffffff), it.name) }
        }

        fun storedColors(properties: Properties, profile: Profile): Map<Int, Ink> {
            require(properties.getProperty("version") == "1")
            require(properties.getProperty("profile") == profile.name)
            return properties.stringPropertyNames().filter { it.startsWith("rgb.") }.associate { key ->
                val rgb = key.removePrefix("rgb.").toInt(16)
                require(rgb in 0..0xffffff)
                val ink = Ink.valueOf(properties.getProperty(key))
                require(ink in profile.fallback)
                (rgb or 0xff000000.toInt()) to ink
            }
        }
    }
}
