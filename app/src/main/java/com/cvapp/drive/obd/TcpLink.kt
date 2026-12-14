package com.cvapp.drive.obd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * An ELM327 over TCP: the Wi-Fi dongles (usually 192.168.0.10:35000), and the test
 * truck on a desk (tools/fake_truck.py; from the Android emulator the PC is 10.0.2.2).
 */
class TcpLink(private val address: String) : BufferedLink() {
    private var socket: Socket? = null

    override suspend fun open(): Unit = withContext(Dispatchers.IO) {
        val host = address.substringBeforeLast(':')
        val port = address.substringAfterLast(':').toIntOrNull() ?: 35000
        val s = Socket()
        try {
            s.connect(InetSocketAddress(host, port), 5000)
        } catch (e: Exception) {
            s.close()
            throw LinkClosed("cannot reach $address: ${e.message}")
        }
        s.tcpNoDelay = true
        socket = s
        thread(name = "cvdrive-tcp", isDaemon = true) {
            val buffer = ByteArray(1024)
            try {
                val input = s.getInputStream()
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    feed(buffer.copyOf(n))
                }
            } catch (_: Exception) {
            }
            markClosed()
        }
    }

    override suspend fun write(data: ByteArray): Unit = withContext(Dispatchers.IO) {
        val s = socket ?: throw LinkClosed()
        if (closed) throw LinkClosed()
        try {
            s.getOutputStream().apply { write(data); flush() }
        } catch (e: Exception) {
            markClosed()
            throw LinkClosed(e.message ?: "write failed")
        }
    }

    override suspend fun close() {
        markClosed()
        withContext(Dispatchers.IO) { try { socket?.close() } catch (_: Exception) {} }
        socket = null
    }
}
