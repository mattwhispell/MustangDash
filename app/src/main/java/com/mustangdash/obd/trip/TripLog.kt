package com.mustangdash.obd.trip

import android.content.Context
import com.mustangdash.obd.log.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Locale

/** Running totals for one trip / drive / fill-up. Times are wall-clock ms. */
data class TripTotals(
    val startedAt: Long = 0L,
    val lastAt: Long = 0L,
    val distanceKm: Double = 0.0,
    val fuelL: Double = 0.0,
    /** Seconds with the car moving, for the average speed. */
    val movingS: Double = 0.0,
    /** Seconds with live data. */
    val liveS: Double = 0.0,
    val maxSpeedKmh: Double = 0.0,
    val maxRpm: Double = 0.0,
) {
    val empty: Boolean get() = liveS <= 0.0

    fun add(now: Long, dtS: Double, kmh: Double, lph: Double?, rpm: Double): TripTotals = copy(
        startedAt = if (startedAt == 0L) now else startedAt,
        lastAt = now,
        distanceKm = distanceKm + kmh * dtS / 3600.0,
        fuelL = fuelL + (lph ?: 0.0) * dtS / 3600.0,
        movingS = movingS + if (kmh > 2) dtS else 0.0,
        liveS = liveS + dtS,
        maxSpeedKmh = maxOf(maxSpeedKmh, kmh),
        maxRpm = maxOf(maxRpm, rpm),
    )

    /** US mpg, or null when too little was driven to say. */
    fun mpg(): Double? = if (fuelL < 0.02 || distanceKm < 0.2) null else (distanceKm / 1.609344) / (fuelL / 3.785411784)

    fun lPer100(): Double? = if (fuelL < 0.02 || distanceKm < 0.2) null else fuelL / distanceKm * 100

    fun avgKmh(): Double? = if (movingS > 10) distanceKm / (movingS / 3600) else null

    fun encode(): String = listOf(startedAt, lastAt, distanceKm, fuelL, movingS, liveS, maxSpeedKmh, maxRpm)
        .joinToString(" ") { it.toString() }   // Double.toString round-trips exactly

    companion object {
        fun decode(s: String): TripTotals? = try {
            val p = s.trim().split(" ")
            TripTotals(p[0].toLong(), p[1].toLong(), p[2].toDouble(), p[3].toDouble(), p[4].toDouble(),
                p[5].toDouble(), p[6].toDouble(), p[7].toDouble())
        } catch (_: Throwable) { null }
    }
}

/**
 * Pure bookkeeping for [TripLog] (unit-tested): a new drive starts after [NEW_DRIVE_GAP_MS] without live data
 * (the head unit kills the app at power-off, so "the app restarted" alone says nothing); the finished drive
 * goes into [history]. A fuel-level jump of [FILL_JUMP_PCT] while stopped is a fill-up.
 */
class TripBook(
    var drive: TripTotals = TripTotals(),
    var fill: TripTotals = TripTotals(),
    var tripA: TripTotals = TripTotals(),
    val history: MutableList<TripTotals> = mutableListOf(),
    /** Last fuel level (%) seen, to spot a fill-up (a jump of [FILL_JUMP_PCT] that shows up while stopped). */
    var stopFuelPct: Double? = null,
    /** The fill-up trip as it was when it was last reset (the tank just refilled), for calibrating with the pump. */
    var lastTank: TripTotals? = null,
    /** Multiplies the airflow fuel estimate; learned from pumped amounts ([learn]). */
    var calFactor: Double = 1.0,
    var calCount: Int = 0,
) {
    /** Starts a new fill-up trip, keeping the old one as [lastTank] if it covered some distance. */
    fun newTank() {
        if (fill.distanceKm >= 1.0) lastTank = fill
        fill = TripTotals()
    }

    /**
     * The pump put [actualL] litres in. Within 20 km of an auto-detected fill-up it's checked against [lastTank];
     * otherwise the current fill-up trip is closed first and becomes the tank. Returns what happened, for the screen and log.
     */
    fun filledUp(actualL: Double?): String {
        // Just after an auto-detected fill-up (fill-up trip still short) the amount belongs to the tank before it.
        if (lastTank == null || fill.distanceKm >= 20.0) newTank()
        val tank = lastTank
        if (actualL == null) return "Fill-up trip reset"
        if (tank == null) return "Fill-up trip reset; no earlier tank to compare the pumped amount with"
        lastTank = null   // each tank is compared once, used or not
        val r = learn(calFactor, calCount, tank.fuelL, actualL, tank.distanceKm)
            ?: return "Fill-up trip reset. Pumped amount not used: needs a tank of 40+ km and 8+ L, within 40%% of the estimate (estimate was %.1f L)".format(Locale.US, tank.fuelL)
        val before = calFactor
        calFactor = r.first; calCount = r.second
        return "Fuel calibration ×%.3f → ×%.3f (pumped %.1f L, estimated %.1f L over %.0f km)".format(Locale.US, before, calFactor, actualL, tank.fuelL, tank.distanceKm)
    }


    /** Returns a log line when something notable happened (new drive, fill-up). */
    fun add(now: Long, dtS: Double, kmh: Double, lph: Double?, rpm: Double, fuelPct: Double?): String? {
        var note: String? = null
        if (!drive.empty && now - drive.lastAt > NEW_DRIVE_GAP_MS) {
            note = closeDrive()
        }
        if (fuelPct != null) {
            val before = stopFuelPct
            if (kmh < 1 && before != null && fuelPct - before >= FILL_JUMP_PCT) {
                newTank()
                note = listOfNotNull(note, "Fill-up detected (fuel %.0f%% → %.0f%%); fill-up trip reset".format(Locale.US, before, fuelPct)).joinToString("; ")
            }
            stopFuelPct = fuelPct
        }
        drive = drive.add(now, dtS, kmh, lph, rpm)
        fill = fill.add(now, dtS, kmh, lph, rpm)
        tripA = tripA.add(now, dtS, kmh, lph, rpm)
        return note
    }

    private fun closeDrive(): String {
        val d = drive
        if (d.distanceKm >= 0.1) {
            history.add(0, d)
            while (history.size > MAX_HISTORY) history.removeAt(history.lastIndex)
        }
        drive = TripTotals()
        return "New drive (last one: %.1f km, %s)".format(Locale.US, d.distanceKm, d.mpg()?.let { "%.1f mpg".format(Locale.US, it) } ?: "no fuel data")
    }

    fun encode(): String = buildString {
        appendLine("v1")
        appendLine("drive ${drive.encode()}")
        appendLine("fill ${fill.encode()}")
        appendLine("tripA ${tripA.encode()}")
        stopFuelPct?.let { appendLine("stopfuel %.2f".format(Locale.US, it)) }
        lastTank?.let { appendLine("lasttank ${it.encode()}") }
        appendLine("cal %.5f %d".format(Locale.US, calFactor, calCount))
        history.forEach { appendLine("hist ${it.encode()}") }
    }

    companion object {
        const val NEW_DRIVE_GAP_MS = 10 * 60_000L
        const val FILL_JUMP_PCT = 15.0
        const val MAX_HISTORY = 20
        /** 2013 Mustang V6 fuel tank: 16.0 US gal. */
        const val TANK_L = 60.6

        /**
         * Distance left on [fuelPct] (PID 2F, % of the tank) at this car's own economy: the fill-up trip once it
         * covers 40+ km, else the saved drives (60+ km together, current drive included), else null. Litres per km
         * come from the fuel estimate, so a fill-up calibration also corrects the range.
         */
        fun rangeKm(fuelPct: Double?, fill: TripTotals, drive: TripTotals, history: List<TripTotals>, tankL: Double = TANK_L): Double? {
            if (fuelPct == null || fuelPct !in 0.0..100.0) return null
            val lPerKm = if (fill.distanceKm >= 40 && fill.fuelL > 1) fill.fuelL / fill.distanceKm else {
                val all = history + drive
                val km = all.sumOf { it.distanceKm }
                val l = all.sumOf { it.fuelL }
                if (km >= 60 && l > 1) l / km else return null
            }
            if (lPerKm !in 0.02..0.5) return null   // outside 2-50 L/100 km it's bad data
            return fuelPct / 100 * tankL / lPerKm
        }

        /**
         * New calibration from one tank: the factor that would have made the estimate match the pump, averaged
         * with up to 4 earlier tanks. Null when the tank is too small to tell, or the result is implausible.
         */
        fun learn(oldFactor: Double, count: Int, estimatedL: Double, actualL: Double, km: Double): Pair<Double, Int>? {
            if (estimatedL < 8 || actualL < 8 || km < 40) return null
            val measured = oldFactor * actualL / estimatedL
            if (actualL / estimatedL !in 0.6..1.4 || measured !in 0.5..2.0) return null
            val w = minOf(count, 4)
            return (oldFactor * w + measured) / (w + 1) to count + 1
        }

        fun decode(text: String): TripBook {
            val b = TripBook()
            for (line in text.lines()) {
                val sp = line.indexOf(' ')
                if (sp < 0) continue
                val key = line.substring(0, sp); val rest = line.substring(sp + 1)
                when (key) {
                    "drive" -> TripTotals.decode(rest)?.let { b.drive = it }
                    "fill" -> TripTotals.decode(rest)?.let { b.fill = it }
                    "tripA" -> TripTotals.decode(rest)?.let { b.tripA = it }
                    "stopfuel" -> b.stopFuelPct = rest.trim().toDoubleOrNull()
                    "hist" -> TripTotals.decode(rest)?.let { b.history += it }
                    "lasttank" -> b.lastTank = TripTotals.decode(rest)
                    "cal" -> rest.trim().split(" ").let { p ->
                        p.getOrNull(0)?.toDoubleOrNull()?.takeIf { it in 0.5..2.0 }?.let { b.calFactor = it }
                        p.getOrNull(1)?.toIntOrNull()?.let { b.calCount = it }
                    }
                }
            }
            return b
        }
    }
}

/** The trip computer's saved state: this drive, since fill-up, trip A and recent drives. Survives restarts. */
object TripLog {
    private var file: File? = null
    private val book = TripBook()
    private var lastSave = 0L

    private val _drive = MutableStateFlow(TripTotals())
    val drive: StateFlow<TripTotals> = _drive.asStateFlow()
    private val _fill = MutableStateFlow(TripTotals())
    val fill: StateFlow<TripTotals> = _fill.asStateFlow()
    private val _tripA = MutableStateFlow(TripTotals())
    val tripA: StateFlow<TripTotals> = _tripA.asStateFlow()
    private val _history = MutableStateFlow<List<TripTotals>>(emptyList())
    val history: StateFlow<List<TripTotals>> = _history.asStateFlow()

    fun init(ctx: Context) {
        val f = File(ctx.filesDir, "trips.txt")
        file = f
        if (f.isFile) try {
            val b = TripBook.decode(f.readText())
            synchronized(book) {
                book.drive = b.drive; book.fill = b.fill; book.tripA = b.tripA; book.stopFuelPct = b.stopFuelPct
                book.history.clear(); book.history += b.history
                book.lastTank = b.lastTank; book.calFactor = b.calFactor; book.calCount = b.calCount
            }
        } catch (_: Throwable) {}
        publish()
    }

    /** Called with each derived-value update while live data flows (not in demo mode). */
    fun add(dtS: Double, kmh: Double, lph: Double?, rpm: Double, fuelPct: Double?, now: Long = System.currentTimeMillis()) {
        if (dtS <= 0 || dtS > 5) return   // a pause in the data isn't driving time
        val note = synchronized(book) { book.add(now, dtS, kmh, lph, rpm, fuelPct) }
        note?.let { LogStore.write(it) }
        publish()
        if (note != null || now - lastSave > 30_000) save(now)
    }

    /** Debug demo: plausible numbers on screen, nothing saved. */
    fun demo() {
        val now = System.currentTimeMillis()
        _drive.value = TripTotals(now - 1_380_000, now, 21.4, 1.71, 1_240.0, 1_380.0, 118.0, 5_210.0)
        _fill.value = TripTotals(now - 5 * 86_400_000L, now, 212.6, 20.9, 14_800.0, 16_900.0, 131.0, 6_300.0)
        _tripA.value = TripTotals(now - 9 * 86_400_000L, now, 388.0, 38.6, 27_000.0, 30_500.0, 131.0, 6_300.0)
        _history.value = List(6) { i ->
            val km = listOf(14.2, 6.8, 33.9, 3.1, 18.7, 9.4)[i]
            TripTotals(now - (i + 1) * 20_000_000L, now - (i + 1) * 20_000_000L + 900_000, km, km / listOf(9.8, 7.1, 11.2, 5.4, 9.1, 8.0)[i],
                800.0, 900.0, 100.0, 4_000.0)
        }
    }

    fun resetTripA() = mutate { it.tripA = TripTotals() }
    fun resetFill() = mutate { it.newTank(); LogStore.write("Fill-up trip reset by hand") }

    /** Fuel calibration: (factor, number of tanks it's learned from). The airflow fuel estimate is multiplied by it. */
    private val _cal = MutableStateFlow(1.0 to 0)
    val cal: StateFlow<Pair<Double, Int>> = _cal.asStateFlow()
    val fuelFactor: Double get() = _cal.value.first

    /** "Filled up" with an optional pumped amount in litres. Returns a one-line result for the screen. */
    fun filledUp(actualL: Double?): String {
        var msg = ""
        mutate { msg = it.filledUp(actualL) }
        LogStore.write("Filled up: $msg")
        return msg
    }

    /** Saves now (power-off warning; the periodic save is every 30 s). */
    fun saveNow() = save(System.currentTimeMillis())

    private fun mutate(f: (TripBook) -> Unit) {
        synchronized(book) { f(book) }
        publish(); save(System.currentTimeMillis())
    }

    private fun publish() = synchronized(book) {
        _drive.value = book.drive; _fill.value = book.fill; _tripA.value = book.tripA; _history.value = book.history.toList()
        _cal.value = book.calFactor to book.calCount
    }

    private fun save(now: Long) {
        lastSave = now
        val f = file ?: return
        val text = synchronized(book) { book.encode() }
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: Throwable) {}
    }
}
