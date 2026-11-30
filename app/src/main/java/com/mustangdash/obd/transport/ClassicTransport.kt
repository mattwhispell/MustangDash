package com.mustangdash.obd.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/** Bluetooth Classic SPP transport, used by most "OBDII" ELM327 dongles that pair with PIN 1234. */
@SuppressLint("MissingPermission")
class ClassicTransport(
    private val adapter: BluetoothAdapter,
    private val device: BluetoothDevice,
    private val log: Logger,
) : ObdTransport {

    override val kind = "Classic SPP"
    override var onData: ((ByteArray) -> Unit)? = null
    override var onDisconnected: ((String) -> Unit)? = null

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var closedByUs = false

    override suspend fun connect() = withContext(Dispatchers.IO) {
        closedByUs = false
        adapter.cancelDiscovery()
        log("SPP: connecting to ${device.name ?: "?"} (${device.address})")
        // The socket is published before connect() so close() can abort a connect that is still paging.
        fun open(s: BluetoothSocket): BluetoothSocket {
            socket = s
            if (closedByUs) { try { s.close() } catch (_: IOException) {}; throw IOException("connect cancelled") }
            s.connect()
            return s
        }
        val s = try {
            open(device.createRfcommSocketToServiceRecord(SPP))
        } catch (e: IOException) {
            if (closedByUs) throw e
            // Some clones only answer on channel 1 via the hidden API.
            log("SPP: standard connect failed (${e.message ?: e.javaClass.simpleName}), trying channel 1")
            val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            open(m.invoke(device, 1) as BluetoothSocket)
        }
        log("SPP: connected")
        val t0 = System.currentTimeMillis()
        thread(name = "spp-reader", isDaemon = true) {
            val buf = ByteArray(1024)
            var total = 0L
            var why = "remote closed the stream (read returned -1)"
            try {
                val input = s.inputStream
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) { total += n; onData?.invoke(buf.copyOf(n)) }
                }
            } catch (e: IOException) {
                why = "read failed: ${e.message ?: e.javaClass.simpleName}"
            }
            if (!closedByUs) {
                val secs = (System.currentTimeMillis() - t0) / 1000.0
                onDisconnected?.invoke("SPP link lost after %.1fs, %d bytes received; %s".format(Locale.US, secs, total, why))
            }
        }
        Unit
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        val s = socket ?: throw IllegalStateException("Not connected")
        s.outputStream.write(data)
        s.outputStream.flush()
    }

    override fun close() {
        closedByUs = true
        try { socket?.close() } catch (_: IOException) {}
        socket = null
    }

    companion object {
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
