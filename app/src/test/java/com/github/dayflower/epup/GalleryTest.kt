package com.github.dayflower.epup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Properties

class GalleryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun installsOneSamplePerProfileAndRemembersDeletion() {
        val root = temporary.newFolder()
        val gallery = Gallery(root)
        val payloads = Profile.entries.associateWith { byteArrayOf(it.ordinal.toByte()) }
        for ((profile, payload) in payloads) {
            gallery.installSample(profile) { payload.inputStream() }
            Gallery(root).installSample(profile) { error("The sample is already installed.") }
            val entry = gallery.list(profile).single()
            assertArrayEquals(payload, entry.png.readBytes())
            val properties =
                Properties().apply {
                    File(entry.directory, "image.properties").inputStream().use(::load)
                }
            assertEquals(profile.fallback.keys, Gallery.storedColors(properties, profile).values.toSet())
        }

        assertTrue(gallery.delete(gallery.list(Profile.FOUR).single()))
        val reopened = Gallery(root)
        reopened.installSample(Profile.FOUR) { error("The sample was deleted.") }
        assertTrue(reopened.list(Profile.FOUR).isEmpty())
        assertEquals(1, reopened.list(Profile.SIX).size)
    }

    @Test
    fun aFailedCopyCanBeRetried() {
        val gallery = Gallery(temporary.newFolder())
        assertThrows(IOException::class.java) {
            gallery.installSample(Profile.SIX) {
                object : InputStream() {
                    override fun read(): Int = throw IOException("Could not read sample.")
                }
            }
        }
        assertTrue(gallery.list(Profile.SIX).isEmpty())

        val payload = byteArrayOf(42)
        gallery.installSample(Profile.SIX) { payload.inputStream() }
        assertArrayEquals(
            payload,
            gallery
                .list(Profile.SIX)
                .single()
                .png
                .readBytes(),
        )
    }
}
