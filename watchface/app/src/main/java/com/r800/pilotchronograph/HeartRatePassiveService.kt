package com.r800.pilotchronograph

import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer

/**
 * Receives batched passive heart-rate samples while the watch face process is idle.
 * The displayed value is the latest stored reading, matching Fit's last sample.
 */
class HeartRatePassiveService : PassiveListenerService() {
    override fun onCreate() {
        super.onCreate()
        FaceTelemetry.ensureStarted(this)
    }

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        FaceTelemetry.acceptPassiveHeartRate(dataPoints)
    }
}
