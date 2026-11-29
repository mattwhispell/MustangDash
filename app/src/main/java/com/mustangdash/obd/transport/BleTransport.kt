package com.mustangdash.obd.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.UUID

/**
 * BLE "serial port" transport. Cheap BLE OBD adapters (including ones built on the RF-Star
 * RF-BM-S02 / TI CC2541 module that the HT500's FCC ID points to) expose a vendor GATT
 * service with one notify characteristic (adapter -> phone) and one write characteristic
 * (phone -> adapter). Vendors use different UUIDs, so we try the well-known layouts first and
 * then fall back to "first notify + first write characteristic in a non-standard service".
 * Every service/characteristic found is logged so unknown adapters can be identified.
 */
@SuppressLint("MissingPermission")
class BleTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val log: Logger,
) : ObdTransport {

    override val kind = "BLE"
    override var onData: ((ByteArray) -> Unit)? = null
    override var onDisconnected: ((String) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null

    private var connectResult: CompletableDeferred<Unit>? = null
    private var descriptorWritten: CompletableDeferred<Boolean>? = null
    private var writeDone: CompletableDeferred<Boolean>? = null
    private val writeMutex = Mutex()
    private var closedByUs = false
    private var ready = false
    private var chunkSize = 20

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                log("BLE: connected, discovering services…")
                // Bigger MTU = fewer chunks; harmless if the adapter refuses.
                if (!g.requestMtu(185)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val msg = "BLE disconnected (status $status)"
                log(msg)
                connectResult?.completeExceptionally(IllegalStateException(msg))
                writeDone?.complete(false)
                g.close()
                if (ready && !closedByUs) onDisconnected?.invoke(msg)
                ready = false
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                chunkSize = (mtu - 3).coerceIn(20, 180)
                log("BLE: MTU $mtu")
            }
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                connectResult?.completeExceptionally(IllegalStateException("Service discovery failed ($status)"))
                return
            }
            dumpServices(g)
            if (!pickCharacteristics(g)) {
                connectResult?.completeExceptionally(
                    IllegalStateException("No serial-style characteristics found on this device")
                )
                return
            }
            enableNotifications(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            descriptorWritten?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        @Deprecated("Deprecated in API 33, but the only callback on Android 9/10 head units")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            val v = c.value ?: return
            onData?.invoke(v.copyOf())
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeDone?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    override suspend fun connect() {
        closedByUs = false
        val result = CompletableDeferred<Unit>()
        connectResult = result
        log("BLE: connecting to ${device.name ?: "?"} (${device.address})")
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(context, false, callback)
        }
        try {
            withTimeout(15_000) { result.await() }
        } catch (e: Throwable) {
            close()
            throw e
        }
        ready = true
    }

    private fun dumpServices(g: BluetoothGatt) {
        for (s in g.services) {
            log("  service ${short(s.uuid)}")
            for (c in s.characteristics) {
                log("    char ${short(c.uuid)} [${props(c.properties)}]")
            }
        }
    }

    private fun pickCharacteristics(g: BluetoothGatt): Boolean {
        val all = g.services
            .filter { short(it.uuid) !in STANDARD_SERVICES }
            .flatMap { it.characteristics }

        fun find(uuid: String) = all.firstOrNull { short(it.uuid).equals(uuid, ignoreCase = true) }

        // Known layouts: (notify, write)
        val known = listOf(
            "FFF1" to "FFF2",          // most ELM327 BLE clones
            "FFE1" to "FFE1",          // HM-10 style single characteristic
            "FFE4" to "FFE9",          // RF-Star / Jinou CC2541 modules (RF-BM-S02)
            "2AF0" to "2AF1",          // OBDLink / Vgate
            "6E400003-B5A3-F393-E0A9-E50E24DCCA9E" to "6E400002-B5A3-F393-E0A9-E50E24DCCA9E", // Nordic UART
        )
        for ((n, w) in known) {
            val nc = find(n)
            val wc = find(w)
            if (nc != null && wc != null && nc.canNotify() && wc.canWrite()) {
                notifyChar = nc; writeChar = wc
                log("BLE: using known layout notify=${short(nc.uuid)} write=${short(wc.uuid)}")
                return true
            }
        }
        // Fallback heuristic.
        val nc = all.firstOrNull { it.canNotify() }
        val wc = nc?.service?.characteristics?.firstOrNull { it.canWrite() } ?: all.firstOrNull { it.canWrite() }
        if (nc != null && wc != null) {
            notifyChar = nc; writeChar = wc
            log("BLE: guessed notify=${short(nc.uuid)} write=${short(wc.uuid)}")
            return true
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun enableNotifications(g: BluetoothGatt) {
        val nc = notifyChar ?: return
        g.setCharacteristicNotification(nc, true)
        val cccd = nc.getDescriptor(CCCD)
        if (cccd == null) {
            log("BLE: no CCCD descriptor, assuming notifications are on")
            connectResult?.complete(Unit)
            return
        }
        cccd.value = if (nc.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        val d = CompletableDeferred<Boolean>()
        descriptorWritten = d
        if (!g.writeDescriptor(cccd)) {
            connectResult?.completeExceptionally(IllegalStateException("Could not enable notifications"))
            return
        }
        d.invokeOnCompletion { connectResult?.complete(Unit) }
    }

    @Suppress("DEPRECATION")
    override suspend fun write(data: ByteArray) = writeMutex.withLock {
        val g = gatt ?: throw IllegalStateException("Not connected")
        val wc = writeChar ?: throw IllegalStateException("Not connected")
        val noResponse = wc.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0 &&
            wc.properties and BluetoothGattCharacteristic.PROPERTY_WRITE == 0
        wc.writeType = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        var off = 0
        while (off < data.size) {
            val end = minOf(off + chunkSize, data.size)
            val done = CompletableDeferred<Boolean>()
            writeDone = done
            wc.value = data.copyOfRange(off, end)
            if (!g.writeCharacteristic(wc)) throw IllegalStateException("BLE write rejected")
            // Even WRITE_NO_RESPONSE gets onCharacteristicWrite once the stack has queued it.
            if (!withTimeout(2_000) { done.await() }) throw IllegalStateException("BLE write failed")
            off = end
        }
    }

    override fun close() {
        closedByUs = true
        ready = false
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Throwable) {
        }
        gatt = null
    }

    private fun BluetoothGattCharacteristic.canNotify() =
        properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0

    private fun BluetoothGattCharacteristic.canWrite() =
        properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0

    companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val STANDARD_SERVICES = setOf("1800", "1801", "180A", "180F")

        /** "0000FFF1-0000-1000-8000-00805F9B34FB" -> "FFF1"; custom 128-bit UUIDs stay full. */
        fun short(u: UUID): String {
            val s = u.toString().uppercase()
            return if (s.startsWith("0000") && s.endsWith("-0000-1000-8000-00805F9B34FB")) s.substring(4, 8) else s
        }

        fun props(p: Int): String = buildList {
            if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("writeNR")
            if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
            if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
        }.joinToString(",")
    }
}
