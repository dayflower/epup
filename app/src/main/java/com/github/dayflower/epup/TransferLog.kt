package com.github.dayflower.epup

import android.os.SystemClock
import android.util.Log
import java.io.IOException

internal object TransferLog {
    private const val TAG = "EpupTransfer"

    fun log(
        transport: TagTransport,
        prepared: PreparedTransfer,
    ): TagTransport {
        val start = SystemClock.elapsedRealtime()

        fun record(message: String) {
            Log.i(TAG, "+${SystemClock.elapsedRealtime() - start} ms $message")
        }
        record(
            "START profile=${prepared.image.profile.name} policy=${prepared.policy.name} compressed=${prepared.payload.compressed} maxTransceive=${transport.maxTransceiveLength}",
        )
        return object : TagTransport by transport {
            override fun exchange(
                request: ByteArray,
                timeoutMillis: Int,
            ): ByteArray {
                // Record D3 addressing and length without logging the user's image data.
                val header = if (request[1].unsigned() == 0xd3) request.copyOf(7) else request
                record("TX ${header.hex()}")
                return try {
                    transport.exchange(request, timeoutMillis).also { reply ->
                        if (request[1].unsigned() == 0xd1) {
                            val tlvs = runCatching { Identification.read(reply).tlvs }.getOrDefault(emptyMap())
                            val summary =
                                listOf(0xc0, 0xa0, 0xd1, 0xe0).joinToString(" ") { tag ->
                                    "%02X=[%s]".format(tag, tlvs[tag]?.hex() ?: "absent")
                                }
                            record("RX D1 status=${reply.takeLast(2).toByteArray().hex()} $summary")
                        } else {
                            record("RX ${reply.hex()}")
                        }
                    }
                } catch (e: IOException) {
                    record("EXCHANGE FAILED ${e.message.orEmpty()}")
                    throw e
                }
            }
        }
    }
}
