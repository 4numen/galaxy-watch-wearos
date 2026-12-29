package com.r800.pilotchronograph

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Present so RECEIVE_BOOT_COMPLETED is meaningful. Wear OS rebinds the active
 * watch face after boot; no extra work is required here.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            FaceTelemetry.ensureStarted(context.applicationContext)
        }
    }
}
