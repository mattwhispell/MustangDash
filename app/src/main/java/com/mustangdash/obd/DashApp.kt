package com.mustangdash.obd

import android.app.Application
import com.mustangdash.obd.log.LogStore
import com.mustangdash.obd.obd.ObdManager
import com.mustangdash.obd.carplay.CarPlay
import com.mustangdash.obd.motion.Motion
import com.mustangdash.obd.climate.ClimateControl
import com.mustangdash.obd.probe.McuTap
import com.mustangdash.obd.probe.HeadUnitProbe

class DashApp : Application() {
    override fun onCreate() {
        super.onCreate()
        LogStore.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            LogStore.write("CRASH in ${t.name}: ${android.util.Log.getStackTraceString(e)}")
            Thread.sleep(300)   // let the log thread flush
            previous?.uncaughtException(t, e)
        }
        com.mustangdash.obd.trip.TripLog.init(this)        // saved trips, before live data can arrive
        com.mustangdash.obd.trip.DriveRecorder.init(this)  // per-drive CSVs
        ObdManager.init(this)
        CarPlay.init(this)
        val debuggable = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        // Passive CAN box listener (Dynavin only; no-op elsewhere). Debug builds record the CAN box every session.
        McuTap.start(this, autoRecord = debuggable)
        Motion.start(this)      // GPS / accelerometer for the Performance and Vehicle pages
        ClimateControl.init(this)
        com.mustangdash.obd.warn.Warnings.init(this)   // over-temp / voltage / tire / check-engine alerts
        // Debug builds: run the probe now and then; it is
        // mirrored to the USB stick by LogStore.
        if (debuggable) HeadUnitProbe.autoRun(this)
    }
}
