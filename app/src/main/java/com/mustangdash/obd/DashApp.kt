package com.mustangdash.obd

import android.app.Application
import com.mustangdash.obd.obd.ObdManager

class DashApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ObdManager.init(this)
    }
}
