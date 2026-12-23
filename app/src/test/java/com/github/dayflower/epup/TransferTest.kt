package com.github.dayflower.epup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class TransferTest {
    private val configRequest = bytes(0, 0xd1, 0, 0, 0)
    private val refreshRequest = bytes(0xf0, 0xd4, 0x85, 0x80, 0)
    private val statusRequest = bytes(0xf0, 0xde, 0, 0, 1)
    private val idle = bytes(0, 0x90, 0)
    private val busy = bytes(1, 0x90, 0)
    private val image = PreparedImage(Profile.SIX, List(57_600) { Ink.WHITE })
    private val prepared = Transfer.prepare(image, Identification.read(config()), LzoPolicy.WHEN_SMALLER)

    private class Script(
        override val maxTransceiveLength: Int = 257,
        private val respond: Script.(ByteArray) -> ByteArray,
    ) : TagTransport {
        val requests = mutableListOf<ByteArray>()
        val timeouts = mutableListOf<Int>()
        val waits = mutableListOf<Long>()
        var millis = 0L

        override fun exchange(
            request: ByteArray,
            timeoutMillis: Int,
        ): ByteArray {
            requests += request
            timeouts += timeoutMillis
            return respond(request)
        }

        fun upload(
            prepared: PreparedTransfer,
            progress: (Progress) -> Unit = {},
        ) {
            Transfer({ millis }, {
                waits += it
                millis += it
            }).upload(this, prepared, progress)
        }

        override fun close() = Unit
    }

    @Test fun confirmsRefreshOnlyAfterExactIdleResponse() {
        var polls = 0
        val script =
            Script {
                when (it[1].unsigned()) {
                    0xd1 -> config()
                    0xd4 -> {
                        millis += 125
                        ack
                    }
                    0xde -> if (polls++ == 0) busy else idle
                    else -> ack
                }
            }
        val states = mutableListOf<Progress>()
        script.upload(prepared, states::add)
        val expected = listOf(configRequest) + prepared.payload.commands + listOf(refreshRequest, statusRequest, statusRequest)
        assertEquals(expected.map { it.hex() }, script.requests.map { it.hex() })
        assertEquals(listOf(3000L, 750L), script.waits)
        assertEquals(Progress.Transferring(0, prepared.payload.commands.size), states.first())
        assertEquals(listOf(Progress.Refreshing(125), Progress.Completed(3750)), states.takeLast(2))
    }

    @Test fun uploadsFourColorImagesThroughTheNormalPathAndConfirmsRefresh() {
        val observed = config(mode = 0x20, d1Tail = ByteArray(5))
        val keychain = Identification.read(observed)
        val colors =
            Profile.FOUR.fallback.keys
                .toList()
        val image = PreparedImage(Profile.FOUR, List(40_000) { colors[it / 10_000] })
        val saved =
            PreparedImage.fromRgb(
                Profile.FOUR,
                image.rgbPixels(),
                Gallery.storedColors(Gallery.metadata(image), Profile.FOUR),
            )
        for (policy in LzoPolicy.entries) {
            val transfer = Transfer.prepare(saved, keychain, policy)
            assertEquals(policy == LzoPolicy.WHEN_SMALLER, transfer.payload.compressed)
            var polls = 0
            val script =
                Script {
                    when (it[1].unsigned()) {
                        0xd1 -> observed
                        0xde -> if (polls++ == 0) busy else idle
                        else -> ack
                    }
                }
            val progress = mutableListOf<Progress>()
            script.upload(transfer, progress::add)
            val expected =
                listOf(configRequest) + transfer.payload.commands +
                    listOf(refreshRequest, statusRequest, statusRequest)
            assertEquals(expected.map { it.hex() }, script.requests.map { it.hex() })
            assertEquals(listOf(3000L, 750L), script.waits)
            assertEquals(listOf(Progress.Refreshing(0), Progress.Completed(3750)), progress.takeLast(2))
        }
    }

    @Test fun rechecksTheVerifiedFourColorConfigurationBeforeSendingAnyImageData() {
        val observed = config(mode = 0x20, d1Tail = ByteArray(5))
        val image = PreparedImage(Profile.FOUR, List(40_000) { Ink.WHITE })
        val transfer = Transfer.prepare(image, Identification.read(observed), LzoPolicy.LITERAL)
        val mismatches =
            listOf(
                config(mode = 0x40, d1Tail = ByteArray(5)),
                config(mode = 0x20, d1Tail = bytes(0, 0, 0, 0, 1)),
                config(mode = 0x20, d1Tail = ByteArray(5), palette = samplePalette),
                config(mode = 0x20, d1Tail = ByteArray(5), capability = 0),
            )
        for (response in mismatches) {
            val script = Script { response }
            val error = assertThrows(TransferError::class.java) { script.upload(transfer) }
            assertEquals(TransferPhase.DESTINATION, error.phase)
            assertArrayEquals(configRequest, script.requests.single())
        }
    }

    @Test fun rejectsExtraDataInEveryAcknowledgment() {
        for ((command, phase) in listOf(0xd3 to TransferPhase.IMAGE, 0xd4 to TransferPhase.REFRESH)) {
            val script =
                Script {
                    when (it[1].unsigned()) {
                        0xd1 -> config()
                        command -> bytes(0, 0x90, 0)
                        else -> ack
                    }
                }
            val error = assertThrows(TransferError::class.java) { script.upload(prepared) }
            assertEquals(phase, error.phase)
            assertEquals(command, script.requests.last()[1].unsigned())
        }
    }

    @Test fun rejectsIncompatibleDestinationsAndTransceiveLimitBeforeSendingImageData() {
        val literal = Transfer.prepare(image, Identification.read(config()), LzoPolicy.LITERAL)
        val scripts =
            listOf(
                Script { config(mode = 0x40) },
                Script { config(mode = 0x20) },
                Script { config(capability = 0) },
                Script { config(capability = 2) },
                Script { config(palette = byteArrayOf()) },
                Script(maxTransceiveLength = 256) { config() },
            )
        for (script in scripts) {
            val error = assertThrows(TransferError::class.java) { script.upload(literal) }
            assertEquals(TransferPhase.DESTINATION, error.phase)
            assertArrayEquals(configRequest, script.requests.single())
        }
    }

    @Test fun acceptsDifferentCompatiblePaletteAndRebuildsPixelCodes() {
        val remapped = samplePalette.copyOf().apply { this[5] = 0x89.toByte() }
        val literal = Transfer.prepare(image, Identification.read(config()), LzoPolicy.LITERAL)
        val script =
            Script {
                when (it[1].unsigned()) {
                    0xd1 -> config(palette = remapped)
                    0xde -> idle
                    else -> ack
                }
            }
        script.upload(literal)
        assertEquals(
            0x11,
            literal.payload.commands
                .first()[16]
                .unsigned(),
        )
        assertEquals(0x99, script.requests[1][16].unsigned())
        assertArrayEquals(statusRequest, script.requests.last())
    }

    @Test fun enforcesRefreshAndOverallDeadlines() {
        val refreshTimeout =
            Script {
                when (it[1].unsigned()) {
                    0xd1 -> config()
                    0xde -> busy
                    else -> ack
                }
            }
        val refreshError = assertThrows(TransferError::class.java) { refreshTimeout.upload(prepared) }
        assertEquals(TransferPhase.REFRESH, refreshError.phase)
        assertEquals(90_000L, refreshTimeout.millis)

        val overallTimeout =
            Script {
                when (it[1].unsigned()) {
                    0xd1 -> config()
                    0xd4 -> {
                        millis = 148_000
                        ack
                    }
                    0xde -> fail("Must stop before status polling").let { idle }
                    else -> ack
                }
            }
        assertThrows(TransferError::class.java) { overallTimeout.upload(prepared) }
        assertEquals(150_000L, overallTimeout.millis)
        assertEquals(listOf(2000L), overallTimeout.waits)

        val lateIdle =
            Script {
                when (it[1].unsigned()) {
                    0xd1 -> config()
                    0xde -> {
                        millis = 90_001
                        idle
                    }
                    else -> ack
                }
            }
        assertThrows(TransferError::class.java) { lateIdle.upload(prepared) }
    }

    @Test fun distinguishesContactLossBeforeAndAfterRefreshRequest() {
        for ((command, phase) in listOf(0xd3 to TransferPhase.IMAGE, 0xd4 to TransferPhase.REFRESH, 0xde to TransferPhase.REFRESH)) {
            val script =
                Script {
                    when (it[1].unsigned()) {
                        0xd1 -> config()
                        command -> throw IOException("Tag lost")
                        else -> ack
                    }
                }
            val error = assertThrows(TransferError::class.java) { script.upload(prepared) }
            assertEquals(phase, error.phase)
            assertEquals(command, script.requests.last()[1].unsigned())
        }
        val unexpectedStatus =
            Script {
                when (it[1].unsigned()) {
                    0xd1 -> config()
                    0xde -> bytes(2, 0x90, 0)
                    else -> ack
                }
            }
        assertEquals(
            TransferPhase.REFRESH,
            assertThrows(TransferError::class.java) { unexpectedStatus.upload(prepared) }.phase,
        )
    }
}
