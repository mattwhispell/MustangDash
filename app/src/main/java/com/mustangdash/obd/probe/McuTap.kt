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
 * One listener is registered when the app starts; every message goes to [CarBus] (decoded for the
 * Vehicle page) and, while [recording], to an mcu_<time>.txt file. It never calls RPC_Command /
 * RPC_Set* / RPC_HandleDnvKeyEvent. The one write it can make is [sendClimate]: RPC_SendInfo with message
 * 0x50700 (E_ProtOS_Can_Air_Control, the same message Dynavin's own climate screens send), only for the
 * codes in [CLIMATE_CODES] and the values 0/1. It doesn't open /dev/ttyMT* (the system reads it).
 *
 * android.dynavin.* isn't in the SDK, so everything goes through reflection and a raw Binder:
 * transaction codes come from the device's own IDynavinOsManager$Stub, and messages are decoded with
 * the device's own McuOriginalInfo.CREATOR. On other devices [start] just does nothing.
 */
object McuTap {
    private const val SERVICE = "dynavinos"
    private const val MANAGER_DESC = "android.dynavin.IDynavinOsManager"
    private const val LISTENER_DESC = "android.dynavin.IMcuListener"

    /** The only IDynavinOsManager calls this class is allowed to make. RPC_SendInfo only via [sendClimate]. */
    private val ALLOWED_CALLS = setOf("RPC_RequestMcuInfoChangedListener", "RPC_RemoveMcuInfoChangedListener", "RPC_SendInfo")

    /** E_ProtOS_Can_Air_Control: payload StrAirControl = `<control:u8> <value:u8>`. */
    const val AIR_CONTROL = 0x50700

    /** The climate controls the app may send (Public_E_Can.E_AIR_CONTROL values). Nothing else goes out. */
    val CLIMATE_CODES = mapOf(
        0x10 to "Climate on/off", 0x11 to "A/C", 0x16 to "Recirculation",
        0x20 to "Max defrost", 0x21 to "Front defrost", 0x22 to "Rear defrost",
        0x41 to "Fan +", 0x42 to "Fan −", 0x51 to "Temp +", 0x52 to "Temp −",
        0x31 to "Air to windshield", 0x32 to "Air to face", 0x33 to "Air to feet",
    )

    private var service: IBinder? = null

    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening.asStateFlow()
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()
    private val _summary = MutableStateFlow("")
    val summary: StateFlow<String> = _summary.asStateFlow()

    private val io = Executors.newSingleThreadExecutor()
    private var listener: Binder? = null
    private var out: PrintWriter? = null
    private val counts = sortedMapOf<String, Int>()
    private var total = 0
    private var lastSummaryAt = 0L
    private var getters: List<Pair<String, Method>> = emptyList()

    private val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var autoRecord = false

    /**
     * Registers the listener (once). Silent no-op where there's no android.dynavin framework. At a cold boot
     * the dynavinos service can register after the app starts, so it's retried every 5 s for 2 minutes.
     * [autoRecord] (debug builds) starts a recording as soon as the listener is up.
     */
    fun start(ctx: Context, autoRecord: Boolean = false, attempt: Int = 0) {
        if (listener != null) return
        this.autoRecord = autoRecord
        try {
            val infoCls = try { Class.forName("android.dynavin.McuOriginalInfo") } catch (_: ClassNotFoundException) { return }
            val svc = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, SERVICE) as IBinder?
            if (svc == null) {
                if (attempt == 0) LogStore.write("MCU tap: '$SERVICE' isn't up yet; retrying every 5 s")
                if (attempt < 24) android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed({ start(ctx, autoRecord, attempt + 1) }, 5_000)
                else LogStore.write("MCU tap: '$SERVICE' never came up")
                return
            }
            @Suppress("UNCHECKED_CAST")
            val creator = infoCls.getField("CREATOR").get(null) as Parcelable.Creator<Any>
            getters = listOf("getCmdId", "getCmdType", "getDataLength", "getIsNeedAck", "getMcuData")
                .mapNotNull { n -> try { n to infoCls.getMethod(n) } catch (_: Throwable) { null } }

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
            listener = l
            service = svc
            _listening.value = true
            LogStore.write("MCU tap: listening to '$SERVICE'" + if (attempt > 0) " (after ${attempt * 5} s)" else "")
            if (autoRecord && !_recording.value) toggleRecording()
        } catch (t: Throwable) {
            val why = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            LogStore.write("MCU tap unavailable: $why")
        }
    }

    /**
     * Sends one climate control to the CAN box (like pressing that climate button). Returns false if it
     * couldn't be sent (not a Dynavin, listener not up, or not an allowed code/value).
     */
    fun sendClimate(code: Int, value: Int = 1): Boolean {
        require(code in CLIMATE_CODES && value in 0..1) { "climate code %02X/%d is not allowed".format(code, value) }
        val svc = service ?: return false
        return try {
            val cls = Class.forName("android.dynavin.McuOriginalInfo")
            val info = cls.getConstructor().newInstance()
            // mCmd = id (bits 0-28) | needAck (bit 29) | type (bits 30-31); type 1 = sent by the head unit.
            cls.getMethod("setCmd", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(info, AIR_CONTROL, false, 1)
            val data = byteArrayOf(code.toByte(), value.toByte())
            cls.getMethod("setDataLength", Int::class.javaPrimitiveType).invoke(info, data.size)
            cls.getMethod("setMcuData", ByteArray::class.java).invoke(info, data)
            call(svc, "RPC_SendInfo") { p ->
                p.writeInt(1)   // non-null parcelable
                (info as Parcelable).writeToParcel(p, 0)
            }
            mark("SENT climate %02X %02X (%s)".format(code, value, CLIMATE_CODES[code]))
            true
        } catch (t: Throwable) {
            val why = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            LogStore.write("Climate send failed: $why")
            false
        }
    }

    /** Starts or stops writing every message to an mcu_<time>.txt file. */
    fun toggleRecording() {
        if (_recording.value) {
            mark("recording stopped")
            io.execute {
                if (out == null && pending.isNotEmpty()) openRecording()
                if (out == null && pending.isNotEmpty()) LogStore.write("CAN box recording lost: storage never became writable (${pending.size} lines)")
                out?.flush(); out?.close(); out = null; recName = null; pending.clear()
            }
            _recording.value = false
            HeadUnitProbe.post("CAN box recording stopped: $total messages. ${countsText()}")
            return
        }
        if (!_listening.value) { HeadUnitProbe.post("CAN box listener isn't available on this device"); return }
        val name = "mcu_${LogStore.stamp()}.txt"
        io.execute {
            recName = name
            counts.clear(); total = 0
            openRecording()
        }
        _recording.value = true
        _step.value = 0
        _summary.value = "Recording… ($name)"
        mark("recording started")
    }

    private var recName: String? = null
    private var lastOpenTry = 0L
    private val pending = ArrayList<String>()

    /**
     * On [io]. Opens the recording file; if storage isn't ready (cold boot, 2026-11-29 22:00: a whole 9-minute
     * recording was lost this way) lines wait in memory and it's retried every 3 s.
     */
    private fun openRecording() {
        val name = recName ?: return
        lastOpenTry = System.currentTimeMillis()
        try {
            val f = File(LogStore.root(), name)
            out = PrintWriter(java.io.FileWriter(f, true).buffered()).apply {
                if (f.length() == 0L) println("# dynavinos MCU messages. columns: time cmdId cmdType len needAck | data hex | ascii")
                pending.forEach { println(it) }
                flush()
            }
            pending.clear()
            HeadUnitProbe.post("CAN box recording to ${f.absolutePath}")
        } catch (t: Throwable) {
            if (pending.isEmpty()) LogStore.write("CAN box recording: can't open $name yet ($t); keeping messages in memory")
            _summary.value = "Recording… waiting for storage"
        }
    }

    /** On [io]: writes a recording line, opening the file first if it isn't open yet. */
    private fun record(line: String) {
        if (out == null && recName != null) {
            if (pending.size < 50_000) pending.add(line)
            if (System.currentTimeMillis() - lastOpenTry > 3_000) openRecording()
            return
        }
        out?.println(line)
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
        val cmd = v["getCmdId"] as? Int ?: return
        val type = v["getCmdType"] as? Int ?: 0
        val buf = v["getMcuData"] as? ByteArray ?: ByteArray(0)
        val len = (v["getDataLength"] as? Int)?.coerceIn(0, buf.size) ?: buf.size
        val bytes = buf.copyOf(len)   // the buffer is fixed-size; only `len` bytes count
        CarBus.onMessage(cmd, type, bytes)
        if (!_recording.value) return

        val now = System.currentTimeMillis()
        val line = "%s cmd=0x%04X type=%s len=%d ack=%s | %s | %s".format(
            ts.format(Date(now)), cmd, type, len, v["getIsNeedAck"],
            bytes.joinToString(" ") { "%02X".format(it) },
            bytes.map { val c = it.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString(""),
        )
        io.execute {
            record(line)
            total++
            val key = "0x%04X".format(cmd)
            counts[key] = (counts[key] ?: 0) + 1
            if (total % 50 == 0) out?.flush()
            if (now - lastSummaryAt > 3_000) {
                lastSummaryAt = now
                _summary.value = "$total messages. ${countsText()}"
            }
        }
    }

    private fun countsText() = counts.entries.joinToString(" ") { "${it.key}×${it.value}" }

    /** Writes a timestamped marker into the MCU file and the session log, to tie messages to actions. */
    fun mark(text: String) {
        val line = "${ts.format(Date())} ### MARK $text"
        io.execute { record(line); out?.flush() }
        LogStore.write("MARK: $text")
    }

    // ------------------------------------------------------------------ guided capture

    /**
     * Still-open questions for a recording. (The 35-step capture of 2026-11-29 already mapped lights,
     * reverse, keys and climate; see docs/dynavin-mcu-protocol.md.)
     */
    val STEPS = listOf(
        "Engine running, MustangDash connected. Wait 20 seconds (baseline)",
        "Plug the iPhone in by USB and start WIRED CarPlay. Wait 30 s: does MustangDash stay connected?",
        "Stop CarPlay / unplug. Wait 30 s",
        "Anything else you want logged (tap Mark when it happens)",
    )

    private val _step = MutableStateFlow(0)
    /** Index into [STEPS] of the step currently shown; == STEPS.size when finished. */
    val step: StateFlow<Int> = _step.asStateFlow()

    fun stepDone() {
        val i = _step.value
        if (i >= STEPS.size) return
        mark("STEP ${i + 1}/${STEPS.size} DONE: ${STEPS[i]}")
        _step.update { it + 1 }
    }

    fun stepBack() { _step.update { (it - 1).coerceAtLeast(0) }; mark("STEP back to ${_step.value + 1}") }
}
