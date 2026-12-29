package com.r800.pilotchronograph

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ProgressBar
import android.widget.TextView
import androidx.health.services.client.HealthServices
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DataTypeAvailability
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.HeartRateAccuracy
import kotlin.math.roundToInt

/**
 * Spot heart-rate reading screen opened from the dial heart-rate badge.
 * The optical sensor reports no contact while it locks on, so that startup
 * period is shown as acquisition. A reading is saved only after the value settles.
 */
class HeartRateMeasureActivity : Activity(), SensorEventListener {

    private lateinit var rootView: android.view.View
    private lateinit var valueView: TextView
    private lateinit var statusView: TextView
    private lateinit var detailView: TextView
    private lateinit var progressView: ProgressBar

    private val handler = Handler(Looper.getMainLooper())
    private val samples = ArrayList<Int>(8)
    private var session = 0
    private var measuring = false
    private var finished = false
    private var usingMeasureClient = false
    private var startedAtMs = 0L
    private var lockedOn = false
    private var settledSamples = 0
    private var noContactSinceMs = 0L
    private var lastAnomaly: String? = null
    private var sensorManager: SensorManager? = null
    private var heartRateSensor: Sensor? = null

    private val measureCallback = object : MeasureCallback {
        override fun onAvailabilityChanged(
            dataType: DeltaDataType<*, *>,
            availability: Availability
        ) {
            onMain { handleAvailability(availability) }
        }

        override fun onDataReceived(data: DataPointContainer) {
            onMain { handleMeasureData(data) }
        }

        override fun onRegistrationFailed(throwable: Throwable) {
            onMain {
                if (finished) return@onMain
                if (heartRateSensor != null) {
                    startSensorFallback()
                } else {
                    fail(getString(R.string.hr_measure_unavailable))
                }
            }
        }
    }

    private val progressTick = object : Runnable {
        override fun run() {
            if (!measuring || finished) return
            renderProgress()
            handler.postDelayed(this, 250L)
        }
    }

    private val timeout = Runnable {
        if (finished) return@Runnable
        stopMeasuring()
        finished = true
        if (samples.isEmpty()) {
            fail(lastAnomaly ?: getString(R.string.hr_measure_none))
        } else {
            valueView.text = samples.last().toString()
            fail(getString(R.string.hr_measure_unstable))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_heart_rate_measure)
        rootView = findViewById(R.id.hr_root)
        valueView = findViewById(R.id.hr_value)
        statusView = findViewById(R.id.hr_status)
        detailView = findViewById(R.id.hr_detail)
        progressView = findViewById(R.id.hr_progress)
        FaceTelemetry.ensureStarted(this)
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        heartRateSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        rootView.setOnClickListener {
            if (finished || !measuring) restartMeasurement()
        }
    }

    override fun onResume() {
        super.onResume()
        if (finished) return
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BODY_SENSORS), REQUEST_SENSORS)
            showIdle(getString(R.string.hr_measure_permission), progress = 0)
            return
        }
        startMeasuring()
    }

    override fun onPause() {
        stopMeasuring()
        super.onPause()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        if (requestCode != REQUEST_SENSORS) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            FaceTelemetry.onPermissionsChanged(this)
            restartMeasurement()
        } else {
            fail(getString(R.string.hr_measure_permission))
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (usingMeasureClient || event.sensor.type != Sensor.TYPE_HEART_RATE) return
        val bpm = event.values.firstOrNull()?.roundToInt() ?: return
        if (bpm <= 0) {
            handleMissingContact()
            return
        }
        if (bpm in 30..240) acceptSample(bpm, accuracyOk = true)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (usingMeasureClient || sensor?.type != Sensor.TYPE_HEART_RATE || finished) return
        when (accuracy) {
            SensorManager.SENSOR_STATUS_NO_CONTACT -> handleMissingContact()
            SensorManager.SENSOR_STATUS_UNRELIABLE -> handleUnreliable()
            SensorManager.SENSOR_STATUS_ACCURACY_LOW ->
                showAnomaly(getString(R.string.hr_measure_low_accuracy), blocking = false)
        }
    }

    private fun restartMeasurement() {
        stopMeasuring()
        finished = false
        lastAnomaly = null
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BODY_SENSORS), REQUEST_SENSORS)
            showIdle(getString(R.string.hr_measure_permission), progress = 0)
            return
        }
        startMeasuring()
    }

    private fun startMeasuring() {
        if (measuring || finished) return
        if (heartRateSensor == null && !packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HEART_RATE)) {
            fail(getString(R.string.hr_measure_unsupported))
            return
        }
        measuring = true
        samples.clear()
        lockedOn = false
        settledSamples = 0
        noContactSinceMs = 0L
        startedAtMs = SystemClock.elapsedRealtime()
        valueView.text = "--"
        statusView.setText(R.string.hr_measure_checking)
        detailView.setText(R.string.hr_measure_checking)
        progressView.progress = 8
        val token = ++session
        val future = HealthServices.getClient(this).measureClient.getCapabilitiesAsync()
        future.addListener(
            {
                val supported = runCatching {
                    DataType.HEART_RATE_BPM in future.get().supportedDataTypesMeasure
                }.getOrDefault(false)
                onMain {
                    if (token != session || finished || !measuring) return@onMain
                    if (supported) {
                        startMeasureClient()
                    } else if (heartRateSensor != null) {
                        startSensorFallback()
                    } else {
                        fail(getString(R.string.hr_measure_unsupported))
                    }
                }
            },
            mainExecutor
        )
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout, MEASURE_TIMEOUT_MS)
        handler.removeCallbacks(progressTick)
        handler.post(progressTick)
    }

    private fun startMeasureClient() {
        usingMeasureClient = true
        statusView.setText(R.string.hr_measure_acquiring)
        detailView.text = elapsedText()
        runCatching {
            HealthServices.getClient(this).measureClient
                .registerMeasureCallback(DataType.HEART_RATE_BPM, measureCallback)
        }.onFailure {
            if (heartRateSensor != null) startSensorFallback()
            else fail(getString(R.string.hr_measure_unavailable))
        }
    }

    private fun startSensorFallback() {
        usingMeasureClient = false
        runCatching {
            HealthServices.getClient(this).measureClient
                .unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, measureCallback)
        }
        val sensor = heartRateSensor
        if (sensor == null) {
            fail(getString(R.string.hr_measure_unavailable))
            return
        }
        statusView.setText(R.string.hr_measure_acquiring)
        detailView.setText(R.string.hr_measure_fallback)
        sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun stopMeasuring() {
        session++
        handler.removeCallbacks(timeout)
        handler.removeCallbacks(progressTick)
        if (!measuring) return
        measuring = false
        runCatching {
            HealthServices.getClient(this).measureClient
                .unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, measureCallback)
        }
        sensorManager?.unregisterListener(this)
    }

    private fun handleAvailability(availability: Availability) {
        if (finished || !measuring) return
        when (availability) {
            DataTypeAvailability.UNAVAILABLE_DEVICE_OFF_BODY ->
                showAnomaly(getString(R.string.hr_measure_off_body))
            DataTypeAvailability.UNAVAILABLE ->
                showAnomaly(getString(R.string.hr_measure_unavailable))
            DataTypeAvailability.ACQUIRING -> {
                if (!lockedOn) showAcquiring()
            }
            DataTypeAvailability.AVAILABLE -> {
                if (!lockedOn && lastAnomaly == null) showAcquiring()
            }
        }
    }

    private fun handleMeasureData(data: DataPointContainer) {
        if (finished || !measuring) return
        val latest = data.getData(DataType.HEART_RATE_BPM).lastOrNull() ?: return
        val status = (latest.accuracy as? HeartRateAccuracy)?.sensorStatus
        val bpm = latest.value.roundToInt()
        when (status) {
            HeartRateAccuracy.SensorStatus.NO_CONTACT -> {
                handleMissingContact()
                return
            }
            HeartRateAccuracy.SensorStatus.UNRELIABLE -> {
                handleUnreliable()
                return
            }
            else -> Unit
        }
        if (bpm <= 0) {
            handleMissingContact()
            return
        }
        if (bpm !in 30..240) return
        val accuracyOk = status != HeartRateAccuracy.SensorStatus.ACCURACY_LOW
        if (!accuracyOk) {
            showAnomaly(getString(R.string.hr_measure_low_accuracy), blocking = false)
        }
        acceptSample(bpm, accuracyOk)
    }

    private fun handleMissingContact() {
        if (finished || !measuring) return
        val now = SystemClock.elapsedRealtime()
        if (noContactSinceMs == 0L) noContactSinceMs = now
        val warmingUp = !lockedOn && now - startedAtMs < WARMUP_MS
        val briefLoss = lockedOn && now - noContactSinceMs < CONTACT_LOSS_MS
        if (warmingUp || briefLoss) {
            if (!lockedOn) showAcquiring()
            return
        }
        showAnomaly(getString(R.string.hr_measure_no_contact))
    }

    private fun handleUnreliable() {
        if (finished || !measuring) return
        if (!lockedOn && SystemClock.elapsedRealtime() - startedAtMs < WARMUP_MS) {
            showAcquiring()
            return
        }
        showAnomaly(getString(R.string.hr_measure_unreliable))
    }

    private fun acceptSample(bpm: Int, accuracyOk: Boolean) {
        if (finished || !measuring) return
        lockedOn = true
        noContactSinceMs = 0L
        lastAnomaly = null
        valueView.text = bpm.toString()
        if (!accuracyOk) {
            statusView.setText(R.string.hr_measure_low_accuracy)
            detailView.text = elapsedText()
            renderProgress()
            return
        }
        settledSamples++
        if (settledSamples <= SETTLE_SAMPLES) {
            statusView.setText(R.string.hr_measure_reading)
            detailView.setText(R.string.hr_measure_hold)
            renderProgress()
            return
        }
        samples.add(bpm)
        statusView.setText(R.string.hr_measure_reading)
        val window = samples.takeLast(STABLE_SAMPLES)
        detailView.text = getString(R.string.hr_measure_progress, window.size, STABLE_SAMPLES)
        renderProgress()
        if (window.size < STABLE_SAMPLES) return
        val min = window.minOrNull() ?: return
        val max = window.maxOrNull() ?: return
        if (max - min > STABLE_SPREAD) {
            detailView.setText(R.string.hr_measure_unstable)
            return
        }
        finishReading(window.sorted()[window.size / 2])
    }

    private fun finishReading(bpm: Int) {
        if (finished) return
        finished = true
        stopMeasuring()
        valueView.text = bpm.toString()
        statusView.setText(R.string.hr_measure_saved)
        detailView.setText(R.string.hr_measure_tap_retry)
        progressView.progress = 100
        FaceTelemetry.recordManualHeartRate(bpm)
    }

    private fun showAcquiring() {
        statusView.setText(R.string.hr_measure_acquiring)
        detailView.text = elapsedText()
        renderProgress()
    }

    private fun showAnomaly(message: String, blocking: Boolean = true) {
        if (finished || !measuring) return
        lastAnomaly = message
        statusView.text = message
        detailView.text = elapsedText()
        if (blocking) {
            samples.clear()
            settledSamples = 0
            lockedOn = false
            if (valueView.text != "--") valueView.text = "--"
        }
        renderProgress()
    }

    private fun fail(message: String) {
        stopMeasuring()
        finished = true
        statusView.text = message
        detailView.setText(R.string.hr_measure_tap_retry)
        progressView.progress = 0
    }

    private fun showIdle(message: String, progress: Int) {
        statusView.text = message
        detailView.setText(R.string.hr_measure_tap_retry)
        progressView.progress = progress
    }

    private fun renderProgress() {
        if (finished) return
        val elapsed = ((SystemClock.elapsedRealtime() - startedAtMs) / 1000L).toInt()
        val samplePart = (samples.size.coerceAtMost(STABLE_SAMPLES) * 12)
        val timePart = ((elapsed * 36) / (MEASURE_TIMEOUT_MS / 1000L).toInt()).coerceAtMost(36)
        progressView.progress = (10 + samplePart + timePart).coerceAtMost(92)
        if (!lockedOn && lastAnomaly == null) {
            detailView.text = elapsedText()
        }
    }

    private fun elapsedText(): String {
        val elapsed = ((SystemClock.elapsedRealtime() - startedAtMs) / 1000L).toInt().coerceAtLeast(0)
        return getString(R.string.hr_measure_elapsed, elapsed)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    companion object {
        private const val REQUEST_SENSORS = 52
        private const val MEASURE_TIMEOUT_MS = 40_000L
        private const val WARMUP_MS = 12_000L
        private const val CONTACT_LOSS_MS = 2_000L
        private const val SETTLE_SAMPLES = 3
        private const val STABLE_SAMPLES = 4
        private const val STABLE_SPREAD = 6
    }
}
