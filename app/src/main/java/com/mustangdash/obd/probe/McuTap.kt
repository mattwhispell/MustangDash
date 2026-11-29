package com.mustangdash.obd.probe

import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable
import com.mustangdash.obd.log.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.PrintWriter
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Passive tap on the Dynavin system service `dynavinos` (android.dynavin.IDynavinOsManager, in the
 * head unit's framework). The service owns the MCU serial link (CAN box data arrives there as
 * ProtocolCmd E_ProtOS_Can_* messages) and fans every MCU message out to registered IMcuListeners.
 *
 * We register one listener and log what arrives. It only calls the two listener calls below,
 * never RPC_SendInfo / RPC_Command / RPC_Set*, so it can't send anything to the MCU or the car. It
 * also doesn't open /dev/ttyMT*, so it can't steal bytes from the system's own reader.
 *
 * android.dynavin.* isn't in the SDK, so everything goes through reflection and a raw Binder:
 * transaction codes come from the device's own IDynavinOsManager$Stub, and messages are decoded with
 * the device's own McuOriginalInfo.CREATOR.
 */
object McuTap {
    private const val SERVICE = "dynavinos"
    private const val MANAGER_DESC = "android.dynavin.IDynavinOsManager"
    private const val LISTENER_DESC = "android.dynavin.IMcuListener"

    /** The only IDynavinOsManager calls this class is allowed to make. */
    private val ALLOWED_CALLS = setOf("RPC_RequestMcuInfoChangedListener", "RPC_RemoveMcuInfoChangedListener")

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _summary = MutableStateFlow("")
    val summary: StateFlow<String> = _summary.asStateFlow()

    private val io = Executors.newSingleThreadExecutor()
    private var service: IBinder? = null
    private var listener: Binder? = null
    private var out: PrintWriter? = null
    private var file: File? = null
    private val counts = sortedMapOf<String, Int>()
    private var total = 0
    private var lastSummaryAt = 0L
    private var getters: List<Pair<String, Method>> = emptyList()

    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun toggle(ctx: Context) = if (_running.value) stop() else start(ctx)

    fun start(ctx: Context) {
        if (_running.value) return
        try {
            val svc = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, SERVICE) as IBinder? ?: error("service '$SERVICE' not found")
            val infoCls = Class.forName("android.dynavin.McuOriginalInfo")
            @Suppress("UNCHECKED_CAST")
            val creator = infoCls.getField("CREATOR").get(null) as Parcelable.Creator<Any>
            getters = listOf("getCmdId", "getCmdType", "getDataLength", "getIsNeedAck", "getMcuData")
                .mapNotNull { n -> try { n to infoCls.getMethod(n) } catch (_: Throwable) { null } }

            val f = File(LogStore.root(), "mcu_${LogStore.stamp()}.txt")
            out = PrintWriter(f.bufferedWriter())
            file = f
            out?.println("# dynavinos MCU messages. columns: time cmdId cmdType len needAck | data hex | ascii")
            out?.flush()
            counts.clear(); total = 0

            val l = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == INTERFACE_TRANSACTION) { reply?.writeString(LISTENER_DESC); return true }
                    if (code == FIRST_CALL_TRANSACTION) {   // onMcuInfoChanged(McuOriginalInfo)
                        try {
                            data.enforceInterface(LISTENER_DESC)
                            if (data.readInt() != 0) onMessage(creator.createFromParcel(data))
                        } catch (t: Throwable) {
                            LogStore.write("MCU tap: bad message: $t")
                        }
                        reply?.writeNoException()
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            l.attachInterface(null, LISTENER_DESC)
            call(svc, "RPC_RequestMcuInfoChangedListener") { p ->
                p.writeStrongBinder(l)
                p.writeString(ctx.packageName)
            }
            service = svc
            listener = l
            _running.value = true
            _summary.value = "Listening… (writing ${f.name})"
            HeadUnitProbe.post("MCU tap: registered with '$SERVICE'; messages go to ${f.absolutePath}")
        } catch (t: Throwable) {
            val why = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            HeadUnitProbe.post("MCU tap failed: $why")
            LogStore.write("MCU tap failed: ${why.stackTraceToString()}")
            cleanup()
        }
    }

    fun stop() {
        val svc = service
        val l = listener
        if (svc != null && l != null) {
            try {
                call(svc, "RPC_RemoveMcuInfoChangedListener") { p -> p.writeStrongBinder(l); p.writeString("com.mustangdash.obd") }
            } catch (t: Throwable) {
                LogStore.write("MCU tap: unregister failed: $t")
            }
        }
        HeadUnitProbe.post("MCU tap stopped: $total messages. ${countsText()}")
        cleanup()
    }

    private fun cleanup() {
        io.execute { out?.flush(); out?.close(); out = null }
        service = null
        listener = null
        _running.value = false
    }

    /** Raw AIDL call with the code looked up from the device's own Stub class. */
    private fun call(svc: IBinder, method: String, args: (Parcel) -> Unit) {
        require(method in ALLOWED_CALLS) { "$method is not an allowed (read-only) dynavinos call" }
        val code = Class.forName("$MANAGER_DESC\$Stub").getDeclaredField("TRANSACTION_$method")
            .apply { isAccessible = true }.getInt(null)
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(MANAGER_DESC)
            args(data)
            svc.transact(code, data, reply, 0)
            reply.readException()
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    private fun onMessage(info: Any) {
        val v = getters.associate { (n, m) -> n to try { m.invoke(info) } catch (_: Throwable) { null } }
        val cmd = (v["getCmdId"] as? Int)
        val bytes = v["getMcuData"] as? ByteArray ?: ByteArray(0)
        val now = System.currentTimeMillis()
        val line = "%s cmd=%s type=%s len=%s ack=%s | %s | %s".format(
            ts.format(Date(now)),
            cmd?.let { "0x%04X".format(it) } ?: "?", v["getCmdType"], v["getDataLength"], v["getIsNeedAck"],
            bytes.joinToString(" ") { "%02X".format(it) },
            bytes.map { val c = it.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString(""),
        )
        io.execute {
            out?.println(line)
            total++
            val key = cmd?.let { "0x%04X".format(it) } ?: "?"
            counts[key] = (counts[key] ?: 0) + 1
            if (total % 50 == 0) out?.flush()
            if (now - lastSummaryAt > 3_000) {
                lastSummaryAt = now
                _summary.value = "$total messages. ${countsText()}"
            }
        }
    }

    private fun countsText() = counts.entries.joinToString(" ") { "${it.key}×${it.value}" }
}
