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
}
