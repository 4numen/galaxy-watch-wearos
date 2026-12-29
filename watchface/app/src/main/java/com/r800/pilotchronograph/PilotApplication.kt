package com.r800.pilotchronograph

import android.app.Application

class PilotApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SilentCanvasComplication.appContext = this
        FaceTelemetry.ensureStarted(this)
    }
}
