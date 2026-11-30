package com.mustangdash.obd.probe

import com.mustangdash.obd.log.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What the head unit's CAN box reports about the car (see docs/dynavin-mcu-protocol.md). */
data class CarState(
    /** False until the first message from the CAN box arrives (or on a non-Dynavin device). */
    val online: Boolean = false,
    val headlights: Boolean? = null,
    val reverse: Boolean? = null,
    /** Ignition (ACC) from the heartbeat. */
    val acc: Boolean? = null,
    /** Outside temperature as the car's own display shows it, °F. */
    val outsideF: Double? = null,
    val climate: Climate? = null,
    /** Last button pressed (steering wheel or climate panel), for the Vehicle page. */
    val lastKey: String? = null,
)

data class Climate(
    val ac: Boolean,
    /** 0 = off .. 7 */
    val fan: Int,
    val recirc: Boolean,
    /** Rear window defroster (StrAirInfo rear_demister, byte 3 bits 2-3). */
    val rearDefrost: Boolean,
    /** Driver set temperature, °F. HI arrives as 409.0 (raw 4090); see [setText]. */
    val setF: Double,
    /** Raw air-direction byte (changes with the mode button). */
    val mode: Int,
) {
    /** "72", or HI / LO for the out-of-range codes (HI = 409.0 °F seen on the car; LO not captured yet). */
    fun setText(imperial: Boolean): String = when {
        setF >= 100 -> "HI"
        setF < 40 -> "LO"
        imperial -> "%.0f°".format(setF)
        else -> "%.0f°".format((setF - 32) * 5 / 9)
    }
}

/** Pure decoders for the dynavinos MCU messages, unit-tested in McuDecodeTest. */
object McuDecode {
    const val HEARTBEAT = 0x00010
    const val KEY = 0x10500
    const val AIR_INFO = 0x58500
    const val OUT_TEMP = 0x58800

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    /** Heartbeat `15 53 01 20`: byte 1 bit 0x40 = headlights (ill), bit 0x04 = reverse. */
    fun heartbeat(b: ByteArray): Pair<Boolean, Boolean>? =
        if (b.size < 2) null else ((u(b, 1) and 0x40) != 0) to ((u(b, 1) and 0x04) != 0)

    /** Heartbeat bit 8 (byte 1 bit 0x01): ACC / ignition on. */
    fun acc(b: ByteArray): Boolean? = if (b.size < 2) null else (u(b, 1) and 0x01) != 0

    /** `01 00 E0 01 E0 01` = 480 = 48.0 °F. */
    fun outsideF(b: ByteArray): Double? = if (b.size < 4) null else u16(b, 2) / 10.0

    /** `41 01 61 30 50 11 BC 02 …`: flags, ?, mode, fan<<4|recirc<<1, ?, ?, set temp (0.1 °F). */
    fun climate(b: ByteArray): Climate? {
        if (b.size < 8) return null
        return Climate(
            ac = (u(b, 0) and 0x80) != 0,
            fan = u(b, 3) shr 4,
            recirc = (u(b, 3) and 0x02) != 0,
            rearDefrost = (u(b, 3) and 0x08) != 0,
            setF = u16(b, 6) / 10.0,
            mode = u(b, 2),
        )
    }

    /** `<u32 ms> <u16 key> <u16 source>`; key 0 = release (null). */
    fun key(b: ByteArray): String? {
        if (b.size < 6) return null
        val code = u16(b, 4)
        return if (code == 0) null else KEY_NAMES[code] ?: "key 0x%X".format(code)
    }

    /** android.dynavin.protocol.McuKey values seen on the Mustang. */
    private val KEY_NAMES = mapOf(
        0x02 to "Source", 0x0C to "Volume +", 0x0E to "Seek next", 0x14 to "Volume −", 0x15 to "Seek previous",
        0x18 to "Mode / voice", 0x190 to "Climate on/off", 0x191 to "Driver seat heat", 0x192 to "Temp +",
        0x193 to "Temp −", 0x194 to "Front defrost", 0x195 to "Rear defrost", 0x196 to "Air direction",
        0x197 to "A/C", 0x198 to "Max A/C", 0x199 to "Fan +", 0x19A to "Fan −", 0x19B to "Recirculation",
        0x19C to "Passenger seat heat",
    )
}

/** Live [CarState], fed by [McuTap]. */
object CarBus {
    private val _state = MutableStateFlow(CarState())
    val state: StateFlow<CarState> = _state.asStateFlow()

    fun onMessage(cmd: Int, type: Int, data: ByteArray) {
        if (type != 2) return   // 1 = sent by the head unit itself
        when (cmd) {
            McuDecode.HEARTBEAT -> McuDecode.heartbeat(data)?.let { (lights, rev) ->
                val acc = McuDecode.acc(data)
                val wasOn = _state.value.acc
                _state.update { it.copy(online = true, headlights = lights, reverse = rev, acc = acc) }
                if (acc == true && wasOn == false) onAccOn?.invoke()
            }
            McuDecode.OUT_TEMP -> McuDecode.outsideF(data)?.let { f -> _state.update { it.copy(online = true, outsideF = f) } }
            McuDecode.AIR_INFO -> McuDecode.climate(data)?.let { c ->
                // Log set temperatures outside the normal range, to learn the LO code.
                if (c.setF !in 50.0..95.0 && c.setF != _state.value.climate?.setF) LogStore.write("Climate set temp raw %.1f".format(c.setF))
                _state.update { it.copy(online = true, climate = c) }
            }
            McuDecode.KEY -> McuDecode.key(data)?.let { k -> _state.update { it.copy(online = true, lastKey = k) } }
            else -> _state.update { if (it.online) it else it.copy(online = true) }
        }
    }

    /** Called when the heartbeat shows the ignition turning on (the app was already running). */
    @Volatile var onAccOn: (() -> Unit)? = null

    /** Debug demo: plausible values so the Vehicle page can be checked without the car. */
    fun demo() {
        _state.value = CarState(true, headlights = true, reverse = false, outsideF = 48.0,
            climate = Climate(ac = true, fan = 3, recirc = false, rearDefrost = false, setF = 72.0, mode = 0x61),
            lastKey = "Volume +", acc = true)
    }
}
