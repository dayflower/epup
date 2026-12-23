package com.github.dayflower.epup

import android.nfc.Tag
import android.nfc.tech.IsoDep
import java.io.IOException

internal class AndroidNfc(
    tag: Tag,
    private val active: () -> Boolean,
) : TagTransport {
    private val connection = IsoDep.get(tag) ?: throw ProtocolError("The tag does not support ISO-DEP.")
    override val maxTransceiveLength get() = connection.maxTransceiveLength

    fun connect() {
        checkActive()
        try {
            connection.connect()
        } catch (e: SecurityException) {
            throw ProtocolError("Android invalidated the NFC tag connection.", e)
        }
    }

    override fun exchange(
        request: ByteArray,
        timeoutMillis: Int,
    ): ByteArray {
        checkActive()
        return try {
            connection.timeout = timeoutMillis
            connection.transceive(request)
        } catch (e: SecurityException) {
            throw ProtocolError("Android invalidated the NFC tag connection.", e)
        }
    }

    override fun close() {
        try {
            connection.close()
        } catch (_: IOException) {
            // A removed tag may already have closed the connection.
        } catch (_: SecurityException) {
            // Android may already have discarded a stale tag handle.
        }
    }

    private fun checkActive() {
        if (!active()) throw ProtocolError("The NFC session ended when the app left the foreground.")
    }
}
