package com.r800.pilotchronograph

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle

class PermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val needed = REQUIRED.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) {
            FaceTelemetry.onPermissionsChanged(this)
            finish()
            return
        }
        requestPermissions(needed.toTypedArray(), REQUEST_CODE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        if (requestCode == REQUEST_CODE) {
            FaceTelemetry.onPermissionsChanged(this)
        }
        finish()
    }

    companion object {
        private const val REQUEST_CODE = 41
        val REQUIRED = arrayOf(
            Manifest.permission.BODY_SENSORS,
            Manifest.permission.ACTIVITY_RECOGNITION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            "com.google.android.wearable.permission.RECEIVE_COMPLICATION_DATA"
        )
    }
}
