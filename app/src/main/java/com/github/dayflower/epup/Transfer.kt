package com.github.dayflower.epup

import java.io.Closeable
import java.io.IOException

internal interface TagTransport : Closeable {
    val maxTransceiveLength: Int

    fun exchange(
        request: ByteArray,
        timeoutMillis: Int,
    ): ByteArray
}

internal sealed interface Progress {
    data class Transferring(
        val sent: Int,
        val total: Int,
    ) : Progress

    data class Refreshing(
        val startedAtMillis: Long,
    ) : Progress

    data class Completed(
        val refreshMillis: Long,
    ) : Progress
}

internal enum class TransferPhase { DESTINATION, IMAGE, REFRESH }

internal class TransferError(
    val phase: TransferPhase,
    message: String,
    cause: Exception,
) : IOException(message, cause)

internal class PreparedTransfer(
    val image: PreparedImage,
    val codes: Map<Ink, Int>,
    val policy: LzoPolicy,
    val payload: D3Payload,
)

internal class Transfer(
    private val now: () -> Long,
    private val sleep: (Long) -> Unit,
) {
    companion object {
        private const val EXCHANGE_TIMEOUT = 3000
        private const val TRANSFER_DEADLINE = 150_000L
        private const val REFRESH_DEADLINE = 90_000L
        private const val FIRST_POLL_DELAY = 3000L
        private const val POLL_INTERVAL = 750L
        private val refresh get() = bytes(0xf0, 0xd4, 0x85, 0x80, 0)
        private val status get() = bytes(0xf0, 0xde, 0, 0, 1)
        private val ack = bytes(0x90, 0)
        private val idle = bytes(0, 0x90, 0)
        private val busy = bytes(1, 0x90, 0)

        fun identify(transport: TagTransport): Keychain = Identification.read(transport.exchange(Identification.request, EXCHANGE_TIMEOUT))

        fun prepare(
            image: PreparedImage,
            keychain: Keychain,
            policy: LzoPolicy,
        ): PreparedTransfer {
            val codes = uploadCodes(image, keychain)
            return PreparedTransfer(
                image,
                codes,
                policy,
                D3.build(PanelEncoding.encode(image, codes), policy),
            )
        }

        fun blockedReason(keychain: Keychain): String? =
            when {
                keychain.profile == null -> keychain.assessment
                keychain.palette == null -> keychain.paletteError ?: "No compatible palette."
                keychain.compression == Compression.UNKNOWN -> "The compression capability could not be determined."
                keychain.compression == Compression.UNSUPPORTED -> "There is no verified raw D2 upload path."
                keychain.profile == Profile.FOUR && !Identification.hasVerifiedFourColorLayout(keychain) ->
                    "This four-color configuration has no verified upload path."
                else -> null
            }

        private fun uploadCodes(
            image: PreparedImage,
            keychain: Keychain,
        ): Map<Ink, Int> {
            blockedReason(keychain, image)?.let { throw ProtocolError(it) }
            return image.colors.associateWith(checkNotNull(keychain.palette)::getValue)
        }

        fun blockedReason(
            keychain: Keychain,
            image: PreparedImage,
        ): String? {
            blockedReason(keychain)?.let { return it }
            if (image.profile != keychain.profile) return "The destination profile does not match the saved image."
            val palette = checkNotNull(keychain.palette)
            val missingInk = image.colors.firstOrNull { it !in palette }
            return missingInk?.let { "The destination palette cannot represent ${it.name.lowercase()}." }
        }
    }

    fun upload(
        transport: TagTransport,
        prepared: PreparedTransfer,
        onProgress: (Progress) -> Unit,
    ) {
        var phase = TransferPhase.DESTINATION
        val deadline = now() + TRANSFER_DEADLINE

        fun remaining(until: Long): Long {
            val left = until - now()
            if (left <= 0) throw ProtocolError("The NFC deadline expired.")
            return left
        }

        fun exchange(
            command: ByteArray,
            until: Long = deadline,
        ): ByteArray {
            val timeout = minOf(EXCHANGE_TIMEOUT.toLong(), remaining(until)).toInt()
            val response = transport.exchange(command, timeout)
            remaining(until)
            return response
        }

        fun waitFor(
            millis: Long,
            until: Long,
        ) {
            sleep(minOf(millis, remaining(until)))
            remaining(until)
        }

        try {
            val destination = Identification.read(exchange(Identification.request))
            val expected = prepared.image.profile
            val actual = destination.profile
            if (actual != null && actual != expected) {
                throw ProtocolError("Detected ${actual.label}. Hold a ${expected.label} against the phone.")
            }
            val codes = uploadCodes(prepared.image, destination)
            val payload =
                if (codes == prepared.codes) {
                    prepared.payload
                } else {
                    D3.build(PanelEncoding.encode(prepared.image, codes), prepared.policy)
                }
            if (transport.maxTransceiveLength < payload.largestCommand) {
                throw ProtocolError(
                    "The phone allows ${transport.maxTransceiveLength} bytes per exchange. This upload needs ${payload.largestCommand}.",
                )
            }

            phase = TransferPhase.IMAGE
            onProgress(Progress.Transferring(0, payload.commands.size))
            payload.commands.forEachIndexed { index, command ->
                val reply = exchange(command)
                if (!reply.contentEquals(ack)) {
                    throw ProtocolError("Invalid D3 response at fragment ${index + 1} (${reply.hex()}).")
                }
                onProgress(Progress.Transferring(index + 1, payload.commands.size))
            }

            val timeout = minOf(EXCHANGE_TIMEOUT.toLong(), remaining(deadline)).toInt()
            phase = TransferPhase.REFRESH
            val response = transport.exchange(refresh, timeout)
            val acknowledged = now()
            remaining(deadline)
            if (!response.contentEquals(ack)) throw ProtocolError("Invalid D4 response (${response.hex()}).")
            onProgress(Progress.Refreshing(acknowledged))
            val refreshDeadline = minOf(deadline, acknowledged + REFRESH_DEADLINE)
            // Both eligible profiles use these timings and status responses.
            waitFor(FIRST_POLL_DELAY, refreshDeadline)
            while (true) {
                val reply = exchange(status, refreshDeadline)
                if (reply.contentEquals(idle)) {
                    onProgress(Progress.Completed(now() - acknowledged))
                    break
                }
                if (!reply.contentEquals(busy)) throw ProtocolError("Unexpected refresh status ${reply.hex()}.")
                waitFor(POLL_INTERVAL, refreshDeadline)
            }
        } catch (e: IOException) {
            val message =
                when (phase) {
                    TransferPhase.DESTINATION -> "Destination check failed."
                    TransferPhase.IMAGE -> "Transfer interrupted. Start a new upload from the beginning."
                    TransferPhase.REFRESH -> "Display refresh could not be confirmed."
                }
            throw TransferError(phase, "$message ${e.message.orEmpty()}".trim(), e)
        }
    }
}
