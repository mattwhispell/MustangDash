package com.mustangdash.obd

import com.mustangdash.obd.trip.TripBook
import com.mustangdash.obd.trip.TripTotals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripBookTest {
    private val t0 = 1_796_000_000_000L

    /** Drives [minutes] at [kmh] using [lph] litres/hour, in 1 s steps starting at [start]. Returns the end time. */
    private fun TripBook.drive(start: Long, minutes: Int, kmh: Double, lph: Double, fuel: Double? = null): Long {
        var t = start
        repeat(minutes * 60) { t += 1_000; add(t, 1.0, kmh, lph, 1_800.0, fuel) }
        return t
    }

    @Test fun economyAndTotals() {
        val b = TripBook()
        b.drive(t0, 30, 60.0, 6.0)   // 30 km on 3 L
        assertEquals(30.0, b.drive.distanceKm, 0.01)
        assertEquals(3.0, b.drive.fuelL, 0.01)
        assertEquals(10.0, b.drive.lPer100()!!, 0.01)
        assertEquals(23.5, b.drive.mpg()!!, 0.1)       // 10 L/100 km ≈ 23.5 US mpg
        assertEquals(60.0, b.drive.avgKmh()!!, 0.1)
        assertNull(TripTotals().mpg())
    }

    @Test fun newDriveAfterTenMinutesWithoutData() {
        val b = TripBook()
        var t = b.drive(t0, 10, 60.0, 6.0)
        t = b.drive(t + 5 * 60_000, 1, 30.0, 3.0)        // 5 min parked: same drive
        assertTrue(b.history.isEmpty())
        val note = b.add(t + 11 * 60_000, 1.0, 0.0, 1.0, 700.0, null)   // 11 min later: new drive
        assertNotNull(note)
        assertEquals(1, b.history.size)
        assertEquals(10.5, b.history[0].distanceKm, 0.05)
        assertTrue(b.drive.distanceKm < 0.01)
        assertEquals(10.5, b.tripA.distanceKm, 0.05)     // trip A and fill-up keep counting
    }

    @Test fun fillUpDetectedOnlyWhenStopped() {
        val b = TripBook()
        var t = b.drive(t0, 10, 60.0, 6.0, fuel = 30.0)
        t = b.drive(t, 1, 50.0, 5.0, fuel = 48.0)         // sloshing while moving: not a fill-up
        assertTrue(b.fill.distanceKm > 9)
        b.add(t + 1_000, 1.0, 0.0, 0.8, 700.0, 30.0)
        val note = b.add(t + 2_000, 1.0, 0.0, 0.8, 700.0, 95.0)
        assertNotNull(note)
        assertTrue(b.fill.distanceKm < 0.01)
    }

    @Test fun survivesSaveAndLoad() {
        val b = TripBook()
        var t = b.drive(t0, 5, 40.0, 4.0, fuel = 50.0)
        b.add(t + 20 * 60_000, 1.0, 10.0, 2.0, 900.0, 49.0)
        val back = TripBook.decode(b.encode())
        assertEquals(b.drive, back.drive)
        assertEquals(b.fill, back.fill)
        assertEquals(b.tripA, back.tripA)
        assertEquals(b.history, back.history)
        assertEquals(49.0, back.stopFuelPct!!, 0.001)
        assertTrue(TripBook.decode("garbage\nhist 1 2").history.isEmpty())
    }

    /** A 100 km tank at 10 L/h and 60 km/h = 16.7 L estimated; the pump says 18.3 L, so the factor becomes ~1.1. */
    @Test fun fillUpCalibratesFuelEstimate() {
        val b = TripBook()
        b.drive(t0, 100, 60.0, 10.0)
        assertEquals(100.0, b.fill.distanceKm, 0.5)
        b.filledUp(18.33)
        assertEquals(1.1, b.calFactor, 0.01)
        assertEquals(1, b.calCount)
        assertTrue("new tank", b.fill.empty)
        assertNull("each tank counts once", b.lastTank)
        // Survives a save/restore.
        val r = TripBook.decode(b.encode())
        assertEquals(b.calFactor, r.calFactor, 1e-4)
        assertEquals(1, r.calCount)
    }

    /** Auto-detected fill-up first, then the pumped amount entered: it's checked against the tank before the jump. */
    @Test fun pumpedAmountAfterAutoDetectedFill() {
        val b = TripBook()
        var t = b.drive(t0, 100, 60.0, 10.0, fuel = 20.0)
        t = b.drive(t, 1, 0.0, 1.0, fuel = 20.0)
        b.add(t + 1_000, 1.0, 0.0, 1.0, 700.0, 95.0)   // fuel jumps while stopped
        assertNotNull(b.lastTank)
        assertTrue(b.fill.distanceKm < 0.1)
        b.drive(t + 2_000, 5, 60.0, 10.0)   // drove 5 km before entering the amount: still the tank before
        b.filledUp(16.0)   // close to the estimate: factor ~0.96
        assertEquals(16.0 / b.calFactor, 16.0 / 0.96, 0.4)
        assertEquals(1, b.calCount)
    }

    @Test fun implausibleOrShortTanksAreIgnored() {
        assertNull(TripBook.learn(1.0, 0, 5.0, 6.0, 100.0))     // too little fuel
        assertNull(TripBook.learn(1.0, 0, 20.0, 21.0, 20.0))    // too short
        assertNull(TripBook.learn(1.0, 0, 20.0, 40.0, 300.0))   // pump says twice the estimate: a partial fill or typo
        val (f, n) = TripBook.learn(1.2, 4, 40.0, 40.0, 400.0)!!
        assertEquals((1.2 * 4 + 1.2) / 5, f, 1e-9)              // estimate already right with ×1.2: stays put
        assertEquals(5, n)
    }

    @Test fun rangeFromFillUpOrRecentDrives() {
        fun trip(km: Double, l: Double) = TripTotals(t0, t0, km, l, 1.0, 1.0)
        // Fill-up trip of 200 km on 20 L (10 L/100 km), half a 60 L tank left: 300 km.
        assertEquals(300.0, TripBook.rangeKm(50.0, trip(200.0, 20.0), TripTotals(), emptyList(), 60.0)!!, 0.01)
        // Fill-up trip too short: the saved drives plus this one (80 km on 6.4 L = 8 L/100 km).
        val hist = listOf(trip(30.0, 2.4), trip(40.0, 3.2))
        assertEquals(375.0, TripBook.rangeKm(50.0, trip(10.0, 1.0), trip(10.0, 0.8), hist, 60.0)!!, 0.01)
        // Not enough driving yet, no fuel level, or nonsense economy: no range.
        assertNull(TripBook.rangeKm(50.0, trip(10.0, 1.0), trip(10.0, 1.0), emptyList()))
        assertNull(TripBook.rangeKm(null, trip(200.0, 20.0), TripTotals(), emptyList()))
        assertNull(TripBook.rangeKm(50.0, trip(200.0, 1.5), TripTotals(), emptyList()))
    }
}
