package com.github.dayflower.epup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal val ack = bytes(0x90, 0)
internal val samplePalette = bytes(0x46, 0xe0, 0, 0x80, 1, 0x81, 2, 0x83, 3, 0x82, 5, 0x86, 7, 0x85)

internal fun config(
    mode: Int = 0x60,
    capability: Int = 1,
    palette: ByteArray? = null,
    vendor: ByteArray = bytes(0x20, 0x1e, 0xa0, 1),
    suffix: ByteArray = byteArrayOf(),
    d1Tail: ByteArray = bytes(0x99),
): ByteArray {
    val size =
        when (mode) {
            0x60 -> bytes(0, 240, 0, 240)
            0x40 -> bytes(0, 200, 0, 200)
            else -> bytes(1, 0x90, 0, 200)
        }
    return bytes(0xc0, vendor.size) + vendor + bytes(0xa0, 7, 0xf0, 7, mode) + size +
        bytes(0xd1, 2 + d1Tail.size, capability, if (mode == 0x60) 0x20 else 0x10) + d1Tail +
        (palette?.let { bytes(0xe0, it.size) + it } ?: byteArrayOf()) + suffix + ack
}

class ProtocolTest {
    @Test fun identifiesExactProfiles() {
        assertEquals(Profile.SIX, Identification.read(config()).profile)
        assertEquals(Profile.FOUR, Identification.read(config(mode = 0x40)).profile)
        assertNull(Identification.read(config(vendor = bytes(0x20, 0x1e, 0xa0, 1, 0))).profile)
        val a0Extended =
            config()
                .toMutableList()
                .apply {
                    this[7] = 8
                    add(15, 0)
                }.toByteArray()
        assertNull(Identification.read(a0Extended).profile)
        val wrongPrefix = config().apply { this[18] = 0x10 }
        assertNull(Identification.read(wrongPrefix).profile)
    }

    @Test fun automaticallySelectsFourColorForTheKnownTwoColorResponse() {
        val device = Identification.read(config(mode = 0x20))
        assertEquals(Profile.FOUR, device.profile)
        assertEquals(Profile.FOUR.fallback, device.palette)
        assertEquals(Compression.SUPPORTED, device.compression)
        assertArrayEquals(bytes(0xf0, 7, 0x20, 1, 0x90, 0, 0xc8), device.tlvs.getValue(0xa0))
        assertNotNull(Transfer.blockedReason(device))
        val verified = Identification.read(config(mode = 0x20, d1Tail = ByteArray(5)))
        assertNull(Transfer.blockedReason(verified))

        assertNull(Identification.read(config(mode = 0x20, palette = samplePalette)).palette)
        assertNull(Identification.read(config(mode = 0x20, vendor = bytes(0))).profile)
        assertNull(Identification.read(config(mode = 0x20, capability = 0)).profile)
        val wrongDimensions = config(mode = 0x20).apply { this[14] = 0xc9.toByte() }
        assertNull(Identification.read(wrongDimensions).profile)
    }

    @Test fun validatesStatusBeforeParsingAndRejectsMalformedTlvs() {
        val badStatus = config(suffix = bytes(0xff)).apply { this[lastIndex] = 1 }
        assertTrue(
            assertThrows(ProtocolError::class.java) { Identification.read(badStatus) }
                .message!!
                .contains("status"),
        )
        for (suffix in listOf(bytes(0xe0), bytes(0xe0, 3, 1), bytes(0xc0, 0))) {
            assertThrows(ProtocolError::class.java) { Identification.read(config(suffix = suffix)) }
        }
        assertEquals(Profile.SIX, Identification.read(config(suffix = bytes(0xb2, 1, 0))).profile)
    }

    @Test fun readsCapabilityIndependently() {
        assertEquals(Compression.SUPPORTED, Identification.read(config()).compression)
        assertEquals(Compression.UNSUPPORTED, Identification.read(config(capability = 0)).compression)
        assertEquals(Compression.UNKNOWN, Identification.read(config(capability = 2)).compression)
        assertEquals(Compression.UNKNOWN, Identification.read(ack).compression)
        assertEquals(Compression.UNKNOWN, Identification.read(bytes(0xd1, 0) + ack).compression)
        assertEquals(Compression.SUPPORTED, Identification.read(bytes(0xd1, 1, 1) + ack).compression)
    }

    @Test fun appliesFallbackAndValidatesE0() {
        assertEquals(Profile.SIX.fallback, Identification.read(config()).palette)
        assertEquals(Profile.FOUR.fallback, Identification.read(config(mode = 0x40)).palette)
        assertEquals(Profile.SIX.fallback, Identification.read(config(palette = samplePalette)).palette)
        assertNull(Identification.read(config(mode = 0x40, palette = samplePalette)).palette)
        val remapped = samplePalette.copyOf().apply { this[3] = 0xfa.toByte() }
        assertEquals(10, Identification.read(config(palette = remapped)).palette!![Ink.BLACK])
        val badTables =
            listOf(
                byteArrayOf(),
                samplePalette.copyOf().apply { this[0] = 0x45 },
                samplePalette.copyOf().apply { this[1] = 0 },
                samplePalette.copyOf(12),
                samplePalette.copyOf().apply { this[4] = 0 },
                samplePalette.copyOf().apply { this[5] = 0x70 },
                samplePalette.copyOf().apply { this[4] = 6 },
            )
        for (table in badTables) {
            val rejected = Identification.read(config(palette = table))
            assertNull(rejected.palette)
            assertNotNull(rejected.paletteError)
        }
    }

    @Test fun packsSixColorRowsIntoFourConsecutiveDestinations() {
        val size = Profile.SIX.size
        val pixels = MutableList(size * size) { Ink.WHITE }
        pixels[size - 1] = Ink.RED
        pixels[size - 2] = Ink.YELLOW
        pixels[0] = Ink.BLACK
        pixels[size * 61 - 1] = Ink.GREEN
        pixels[size * 61 - 2] = Ink.BLUE
        pixels[size * size - 1] = Ink.YELLOW
        val data = PanelEncoding.encode(PreparedImage(Profile.SIX, pixels), Profile.SIX.fallback)
        assertEquals(listOf(7200, 7200, 7200, 7200), data.map { it.size })
        assertEquals(0x32, data[0][0].unsigned())
        assertEquals(0x10, data[0][119].unsigned())
        assertEquals(0x65, data[1][0].unsigned())
        assertEquals(0x21, data[3][7080].unsigned())
    }

    @Test fun packsFourColorColumnsWithBothReferenceTransforms() {
        val size = Profile.FOUR.size
        val pixels = MutableList(size * size) { Ink.WHITE }
        pixels[0] = Ink.BLACK
        pixels[1] = Ink.WHITE
        pixels[2] = Ink.YELLOW
        pixels[3] = Ink.RED
        pixels[size - 1] = Ink.BLACK
        pixels[size - 2] = Ink.RED
        pixels[size - 3] = Ink.YELLOW
        pixels[size - 4] = Ink.BLACK
        pixels[size * 2 - 1] = Ink.RED
        val image = PreparedImage(Profile.FOUR, pixels)
        val hipoink = PanelEncoding.encode(image, Profile.FOUR.fallback).single()
        val goodDisplay = PanelEncoding.encode(image, Profile.FOUR.fallback, FourColorOrientation.GOOD_DISPLAY).single()
        assertEquals(10_000, hipoink.size)
        assertEquals(0x38, hipoink[0].unsigned())
        assertEquals(0xd5, hipoink[50].unsigned())
        assertEquals(0x1b, goodDisplay[0].unsigned())
    }

    @Test fun fragmentsEveryBlockAndResetsNumbersForEachDestination() {
        val payload = D3.build(List(4) { ByteArray(7200) }, LzoPolicy.LITERAL)
        assertEquals(128, payload.commands.size)
        assertEquals(257, payload.largestCommand)
        assertEquals(4 * (2012 * 3 + 1209) + 128 * 7, payload.byteCount)
        for (destination in 0..3) {
            for (block in 0..3) {
                val streams = if (block == 3) 5 else 9
                for (fragment in 0 until streams) {
                    val command = payload.commands[destination * 32 + block * 9 + fragment]
                    val last = fragment == streams - 1
                    assertArrayEquals(
                        bytes(
                            0xf0,
                            0xd3,
                            destination,
                            if (last) 1 else 0,
                            command.size - 5,
                            block,
                            fragment,
                        ),
                        command.copyOf(7),
                    )
                    assertEquals(
                        if (!last) {
                            257
                        } else if (block == 3) {
                            216
                        } else {
                            19
                        },
                        command.size,
                    )
                }
            }
        }
    }

    @Test fun choosesAWholeImagePolicyByFragmentedApduSize() {
        val raw = listOf(ByteArray(4000).apply { this[2000] = 1 })
        val smaller =
            D3.build(raw, LzoPolicy.WHEN_SMALLER) {
                ByteArray(if (it[0] == 0.toByte()) 2013 else 20)
            }
        assertTrue(smaller.compressed)
        assertEquals(20, smaller.commands.last().size - 7)
        assertEquals(2013, smaller.commands.filter { it[5] == 0.toByte() }.sumOf { it.size - 7 })

        val tie = D3.build(raw, LzoPolicy.WHEN_SMALLER) { ByteArray(2012) }
        val larger = D3.build(raw, LzoPolicy.WHEN_SMALLER) { ByteArray(2013) }
        assertFalse(tie.compressed)
        assertFalse(larger.compressed)
        val fewerHeaders =
            D3.build(raw, LzoPolicy.WHEN_SMALLER) {
                ByteArray(if (it[0] == 0.toByte()) 2000 else 2024)
            }
        val overheadTie =
            D3.build(raw, LzoPolicy.WHEN_SMALLER) {
                ByteArray(if (it[0] == 0.toByte()) 2000 else 2031)
            }
        assertTrue(fewerHeaders.compressed)
        assertFalse(overheadTie.compressed)
    }

    @Test fun lzoFramesMatchReferenceStreams() {
        val one = bytes(0xcd)
        assertArrayEquals(bytes(18, 0xcd, 0x11, 0, 0), Lzo1x.literal(one))
        val repeated = ByteArray(2000) { 0xab.toByte() }
        val literal = Lzo1x.literal(repeated)
        assertArrayEquals(bytes(0, 0, 0, 0, 0, 0, 0, 0, 197), literal.copyOf(9))
        assertArrayEquals(repeated, literal.copyOfRange(9, literal.size - 3))
        assertArrayEquals(
            bytes(18, 0xab, 32, 0, 0, 0, 0, 0, 0, 0, 181, 0, 0, 17, 0, 0),
            Lzo1x.compress(repeated),
        )
    }
}
