package com.mustangdash.obd.transport

/**
 * A byte pipe to an OBD adapter. Implementations: [BleTransport] (BLE GATT "UART"),
 * [ClassicTransport] (Bluetooth Classic SPP / RFCOMM).
 */
interface ObdTransport {
    /** Human readable description shown in the UI ("BLE", "Classic SPP"). */
    val kind: String

    /** Connects and returns once bytes can be written. Throws on failure. */
    suspend fun connect()

    suspend fun write(data: ByteArray)

    fun close()

    /** Called (from any thread) for every chunk of bytes received. */
    var onData: ((ByteArray) -> Unit)?

    /** Called when the link drops unexpectedly. */
    var onDisconnected: ((String) -> Unit)?
}

/** Sink for diagnostic messages (shown in the Terminal tab). */
typealias Logger = (String) -> Unit
