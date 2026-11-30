package com.mustangdash.obd

import com.mustangdash.obd.trip.DriveRecorder
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class DriveRecorderTest {
    @Test fun summarizeReadsDistanceAndTopSpeed() {
        val f = File(System.getProperty("java.io.tmpdir"), "drive_20261130_071502.csv")
        f.writeText(buildString {
            appendLine(DriveRecorder.HEADER)
            // 60 s at 72 km/h in 0.25 s rows = 1.2 km, then a 30 s gap (not counted), then one row at 90.
            for (i in 0..240) appendLine("07:15:%02d.000,%.2f,72,2000,20,30,15,90,80,14.1,4,0.01,0,4.5".format(i / 4 % 60, i * 0.25))
            appendLine("07:16:40.000,90.00,90,2500,30,40,25,91,80,14.1,5,0,0,6")
        })
        val d = DriveRecorder.summarize(f)
        assertEquals(242, d.rows)
        assertEquals(1.2, d.distanceKm, 0.01)
        assertEquals(90.0, d.maxKmh, 0.001)
        assertEquals(1, f.delete().compareTo(false))
    }
}
