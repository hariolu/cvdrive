package com.cvapp.drive.obd

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout

/** The wire to a dongle: a byte stream with no framing of its own. */
interface Link {
    suspend fun open()
    suspend fun write(data: ByteArray)
    /** Everything up to and including [delimiter]; throws on timeout or a closed link. */
    suspend fun readUntil(delimiter: Byte, timeoutMs: Long): ByteArray
    /** Forget anything unread: a late reply to an earlier question must not pass for this one's. */
    fun discard()
    suspend fun close()
}

class LinkClosed(message: String = "link closed") : Exception(message)

/**
 * A link whose bytes arrive by callback (BLE notifications, a test's fake dongle).
 * [feed] may be called from any thread.
 */
abstract class BufferedLink : Link {
    private val lock = Any()
    private val buffer = java.io.ByteArrayOutputStream()
    private val changed = Channel<Unit>(Channel.CONFLATED)
    @Volatile protected var closed = false

    protected fun feed(data: ByteArray) {
        synchronized(lock) { buffer.write(data) }
        changed.trySend(Unit)
    }

    protected fun markClosed() {
        closed = true
        changed.trySend(Unit)
    }

    override suspend fun readUntil(delimiter: Byte, timeoutMs: Long): ByteArray = withTimeout(timeoutMs) {
        while (true) {
            synchronized(lock) {
                val bytes = buffer.toByteArray()
                val index = bytes.indexOf(delimiter)
                if (index >= 0) {
                    buffer.reset()
                    buffer.write(bytes, index + 1, bytes.size - index - 1)
                    return@withTimeout bytes.copyOfRange(0, index + 1)
                }
            }
            if (closed) throw LinkClosed()
            changed.receive()
        }
        @Suppress("UNREACHABLE_CODE")
        ByteArray(0)
    }

    override fun discard() {
        synchronized(lock) { buffer.reset() }
    }
}
