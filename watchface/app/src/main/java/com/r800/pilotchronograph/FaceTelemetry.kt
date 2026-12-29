package com.r800.pilotchronograph

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Resources
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerCallback
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationText
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Cached face data. Sensors, battery broadcasts, and complications write here.
 * The renderer only reads the already-formatted strings.
 */
object FaceTelemetry {
    const val SLOT_HEART_RATE = 10
    const val SLOT_STEPS = 20
    const val SLOT_WEATHER = 30
    const val SLOT_BATTERY = 40

    private const val WEATHER_MIN_INTERVAL_MS = 30L * 60L * 1000L
    private const val PREFS = "pilot_face"
    private const val KEY_STEP_DAY = "step_day"
    private const val KEY_STEP_LAST = "step_last"
    private const val KEY_STEP_DAILY = "step_daily"
    private const val KEY_LAST_HR = "last_hr"

    @Volatile var heartRateText: String = "--"
        private set
    @Volatile var stepsText: String = "--"
        private set
    @Volatile var batteryPercent: Int = 0
        private set
    @Volatile var batteryText: String = "--%"
        private set
    @Volatile var dayText: String = "---"
        private set
    @Volatile var dateText: String = "--"
        private set
    @Volatile var tempText: String = "--°C"
        private set
    @Volatile var highLowText: String = "H: --° L: --°"
        private set
    @Volatile var windText: String = "-- m/s"
        private set
    @Volatile var windBearingDeg: Float = 0f
        private set
    @Volatile var hasWindBearing: Boolean = false
        private set
    @Volatile var weatherKind: WeatherKind = WeatherKind.PARTLY
        private set

    @Volatile private var invalidate: (() -> Unit)? = null
    @Volatile private var started = false
    @Volatile private var heartRateRegistered = false
    @Volatile private var stepsRegistered = false
    @Volatile private var passiveHeartRateRegistered = false
    @Volatile private var passiveServiceRegistered = false
    @Volatile private var interactiveVisible = false
    @Volatile private var lastPassiveHeartRateMs = 0L

    private var appContext: Context? = null
    private var sensorManager: SensorManager? = null
    private var heartRateSensor: Sensor? = null
    private var stepSensor: Sensor? = null
    private var prefs: SharedPreferences? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var complicationHeartRate: Int? = null
    private var lastHeartRate: Int? = null
    private val heartRateSamples = IntArray(5)
    private var heartRateSampleCount = 0
    private var heartRateAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var complicationSteps: Int? = null
    private var sensorSteps: Int? = null
    private var lastWeatherApplyMs = 0L
    private var fetchedWeatherUntilMs = 0L
    private var cachedDayKey = Int.MIN_VALUE
    private var localeTag: String = ""

    private val passiveHeartRateCallback = object : PassiveListenerCallback {
        override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
            acceptPassiveHeartRate(dataPoints)
        }

        override fun onRegistrationFailed(throwable: Throwable) {
            passiveHeartRateRegistered = false
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level < 0) return
            setBattery(((level * 100f) / scale).roundToInt().coerceIn(0, 100))
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_HEART_RATE -> acceptHeartRateSample(event)
                Sensor.TYPE_STEP_COUNTER -> {
                    val total = event.values.firstOrNull()?.roundToInt() ?: return
                    updateDailySteps(total)
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            if (sensor?.type == Sensor.TYPE_HEART_RATE) {
                heartRateAccuracy = accuracy
            }
        }
    }

    fun setInvalidateCallback(callback: (() -> Unit)?) {
        invalidate = callback
    }

    @Synchronized
    fun ensureStarted(context: Context) {
        if (started) return
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sensorManager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        heartRateSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_HEART_RATE)
        stepSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        lastHeartRate = prefs?.getInt(KEY_LAST_HR, -1)?.takeIf { it in 30..240 }
        publishHeartRate()
        startPassiveHeartRate(app)
        val sticky = app.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (sticky != null) batteryReceiver.onReceive(app, sticky)
        started = true
        refreshSensors()
        WeatherUpdater.refreshIfNeeded(app)
        requestRedraw()
    }

    @Synchronized
    fun onPermissionsChanged(context: Context) {
        ensureStarted(context)
        startPassiveHeartRate(context.applicationContext)
        refreshSensors()
        WeatherUpdater.refreshIfNeeded(context.applicationContext)
    }

    @Synchronized
    fun setInteractiveVisible(visible: Boolean, ambient: Boolean) {
        interactiveVisible = visible && !ambient
        refreshSensors()
        if (interactiveVisible) {
            appContext?.let {
                WeatherUpdater.refreshIfNeeded(it)
                startPassiveHeartRate(it)
                flushPassiveHeartRate(it)
            }
        }
    }

    fun refreshDate(zonedDateTime: ZonedDateTime) {
        val locale = Locale.getDefault()
        val tag = locale.toLanguageTag()
        val dayKey = zonedDateTime.year * 1000 + zonedDateTime.dayOfYear
        if (dayKey == cachedDayKey && tag == localeTag) return
        cachedDayKey = dayKey
        localeTag = tag
        val dayFormatter = DateTimeFormatter.ofPattern("EEE", locale)
        dayText = zonedDateTime.format(dayFormatter).uppercase(locale)
        dateText = zonedDateTime.dayOfMonth.toString()
    }

    fun onComplication(slotId: Int, data: ComplicationData, resources: Resources, instant: Instant) {
        if (!hasLivePayload(data)) return
        when (slotId) {
            SLOT_HEART_RATE -> {
                val title = complicationTitle(data, resources, instant).orEmpty()
                val text = complicationText(data, resources, instant).orEmpty()
                // Fit's metric complication defaults to steps until heart rate is selected.
                val looksLikeSteps = title.contains("step", ignoreCase = true) ||
                    text.contains("step", ignoreCase = true)
                val looksLikeHeart = title.contains("heart", ignoreCase = true) ||
                    text.contains("bpm", ignoreCase = true) ||
                    title.contains("bpm", ignoreCase = true)
                if (looksLikeSteps || !looksLikeHeart) {
                    if (looksLikeSteps) {
                        parseIntComplication(data, resources, instant)?.let {
                            complicationSteps = it
                            publishSteps()
                        }
                    }
                    return
                }
                val bpm = parseIntComplication(data, resources, instant)?.takeIf { it in 30..240 } ?: return
                complicationHeartRate = bpm
                storeHeartRate(bpm, fromPassive = true)
            }
            SLOT_STEPS -> {
                parseIntComplication(data, resources, instant)?.let {
                    complicationSteps = it
                    publishSteps()
                }
            }
            SLOT_BATTERY -> {
                // The sticky battery broadcast is the primary source. Complication
                // battery is only used until that first broadcast arrives.
                if (batteryText != "--%") return
                val ranged = (data as? RangedValueComplicationData)?.value?.roundToInt()
                val parsed = ranged ?: parseIntComplication(data, resources, instant)
                if (parsed != null) setBattery(parsed.coerceIn(0, 100))
            }
            SLOT_WEATHER -> ingestWeather(data, resources, instant)
        }
    }

    private fun hasLivePayload(data: ComplicationData): Boolean {
        return when (data.type) {
            ComplicationType.NO_DATA,
            ComplicationType.EMPTY,
            ComplicationType.NOT_CONFIGURED,
            ComplicationType.NO_PERMISSION -> false
            else -> true
        }
    }

    fun applyFetchedWeather(weather: FetchedWeather) {
        val now = System.currentTimeMillis()
        lastWeatherApplyMs = now
        fetchedWeatherUntilMs = now + WEATHER_MIN_INTERVAL_MS
        tempText = weather.tempLabel
        highLowText = weather.highLowLabel
        windText = weather.windLabel
        hasWindBearing = weather.bearing != null
        windBearingDeg = weather.bearing ?: 0f
        weatherKind = weather.kind
        requestRedraw()
    }

    private fun ingestWeather(data: ComplicationData, resources: Resources, instant: Instant) {
        val now = System.currentTimeMillis()
        // A successful network fetch already filled temperature, high/low, and wind.
        if (now < fetchedWeatherUntilMs) return
        val hasWeather = tempText != "--°C"
        if (hasWeather && now - lastWeatherApplyMs < WEATHER_MIN_INTERVAL_MS) return

        val body = complicationText(data, resources, instant)
        val title = complicationTitle(data, resources, instant)
        if (body.isNullOrBlank() && title.isNullOrBlank()) return
        val combined = listOfNotNull(title, body).joinToString(" ")
        if (combined.isBlank() || combined == ComplicationText.PLACEHOLDER.toString()) return

        val parsed = WeatherParser.parse(combined) ?: return
        lastWeatherApplyMs = now
        tempText = parsed.tempLabel
        if (!parsed.highLowLabel.contains("--")) highLowText = parsed.highLowLabel
        if (parsed.windLabel != "-- m/s") windText = parsed.windLabel
        if (parsed.bearing != null) {
            hasWindBearing = true
            windBearingDeg = parsed.bearing
        }
        weatherKind = parsed.kind
        requestRedraw()
    }

    private fun publishHeartRate() {
        val bpm = complicationHeartRate ?: lastHeartRate
        val next = bpm?.toString() ?: "--"
        if (next != heartRateText) {
            heartRateText = next
            requestRedraw()
        }
    }

    private fun publishSteps() {
        val steps = complicationSteps ?: sensorSteps
        val next = if (steps == null) "--" else formatGrouped(steps)
        if (next != stepsText) {
            stepsText = next
            requestRedraw()
        }
    }

    private fun setBattery(percent: Int) {
        if (percent == batteryPercent && batteryText != "--%") return
        batteryPercent = percent
        batteryText = "$percent%"
        requestRedraw()
    }

    private fun updateDailySteps(totalSinceBoot: Int) {
        val store = prefs ?: return
        val today = LocalDate.now().toEpochDay().toInt()
        val storedDay = store.getInt(KEY_STEP_DAY, Int.MIN_VALUE)
        val lastTotal = store.getInt(KEY_STEP_LAST, -1)
        var daily = if (storedDay == today) store.getInt(KEY_STEP_DAILY, 0) else 0
        if (lastTotal >= 0) {
            daily += if (totalSinceBoot >= lastTotal) {
                totalSinceBoot - lastTotal
            } else {
                totalSinceBoot
            }
        }
        store.edit()
            .putInt(KEY_STEP_DAY, today)
            .putInt(KEY_STEP_LAST, totalSinceBoot)
            .putInt(KEY_STEP_DAILY, daily)
            .apply()
        sensorSteps = daily.coerceAtLeast(0)
        publishSteps()
    }

    private fun refreshSensors() {
        val context = appContext ?: return
        val manager = sensorManager ?: return
        val wantHeart = interactiveVisible &&
            hasPermission(context, Manifest.permission.BODY_SENSORS) &&
            heartRateSensor != null
        val wantSteps = hasPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) &&
            stepSensor != null

        if (wantHeart && !heartRateRegistered) {
            heartRateSampleCount = 0
            manager.registerListener(sensorListener, heartRateSensor, SensorManager.SENSOR_DELAY_NORMAL)
            heartRateRegistered = true
        } else if (!wantHeart && heartRateRegistered) {
            manager.unregisterListener(sensorListener, heartRateSensor)
            heartRateRegistered = false
            heartRateSampleCount = 0
        }

        if (wantSteps && !stepsRegistered) {
            manager.registerListener(
                sensorListener,
                stepSensor,
                SensorManager.SENSOR_DELAY_NORMAL
            )
            stepsRegistered = true
        } else if (!wantSteps && stepsRegistered) {
            manager.unregisterListener(sensorListener, stepSensor)
            stepsRegistered = false
        }
    }

    fun acceptPassiveHeartRate(dataPoints: DataPointContainer) {
        val latest = dataPoints.getData(DataType.HEART_RATE_BPM)
            .mapNotNull { point -> point.value.roundToInt().takeIf { it in 30..240 } }
            .lastOrNull() ?: return
        storeHeartRate(latest, fromPassive = true)
    }

    private fun acceptHeartRateSample(event: SensorEvent) {
        val bpm = event.values.firstOrNull()?.roundToInt() ?: return
        // Charging and off-wrist samples arrive as 0. Keep the last real reading.
        if (bpm !in 30..240) return
        if (heartRateSampleCount < heartRateSamples.size) {
            heartRateSamples[heartRateSampleCount++] = bpm
        } else {
            for (i in 1 until heartRateSamples.size) heartRateSamples[i - 1] = heartRateSamples[i]
            heartRateSamples[heartRateSamples.lastIndex] = bpm
        }
        if (heartRateSampleCount < 4) return
        var min = heartRateSamples[0]
        var max = heartRateSamples[0]
        for (i in 0 until heartRateSampleCount) {
            val sample = heartRateSamples[i]
            if (sample < min) min = sample
            if (sample > max) max = sample
        }
        if (max - min > 8) return
        val passiveFresh = lastPassiveHeartRateMs != 0L &&
            System.currentTimeMillis() - lastPassiveHeartRateMs < 30L * 60L * 1000L
        if (passiveFresh) return
        val sorted = heartRateSamples.copyOf(heartRateSampleCount)
        sorted.sort()
        storeHeartRate(sorted[heartRateSampleCount / 2], fromPassive = false)
    }

    fun recordManualHeartRate(bpm: Int) {
        if (bpm !in 30..240) return
        lastHeartRate = bpm
        complicationHeartRate = null
        prefs?.edit()?.putInt(KEY_LAST_HR, bpm)?.apply()
        publishHeartRate()
    }

    private fun storeHeartRate(bpm: Int, fromPassive: Boolean) {
        if (fromPassive) lastPassiveHeartRateMs = System.currentTimeMillis()
        if (bpm == lastHeartRate && heartRateText == bpm.toString()) return
        lastHeartRate = bpm
        complicationHeartRate = null
        prefs?.edit()?.putInt(KEY_LAST_HR, bpm)?.apply()
        publishHeartRate()
    }

    private fun startPassiveHeartRate(context: Context) {
        if (!hasPermission(context, Manifest.permission.BODY_SENSORS)) return
        val config = PassiveListenerConfig.builder()
            .setDataTypes(setOf(DataType.HEART_RATE_BPM))
            .build()
        val client = HealthServices.getClient(context).passiveMonitoringClient
        if (!passiveHeartRateRegistered) {
            runCatching {
                client.setPassiveListenerCallback(config, passiveHeartRateCallback)
                passiveHeartRateRegistered = true
            }
        }
        if (!passiveServiceRegistered) {
            runCatching {
                client.setPassiveListenerServiceAsync(HeartRatePassiveService::class.java, config)
                passiveServiceRegistered = true
            }
        }
    }

    private fun flushPassiveHeartRate(context: Context) {
        if (!passiveHeartRateRegistered && !passiveServiceRegistered) return
        runCatching {
            HealthServices.getClient(context).passiveMonitoringClient.flushAsync()
        }
    }

    private fun hasPermission(context: Context, permission: String): Boolean {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestRedraw() {
        val callback = invalidate ?: return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            callback()
        } else {
            mainHandler.post { invalidate?.invoke() }
        }
    }

    private fun parseIntComplication(
        data: ComplicationData,
        resources: Resources,
        instant: Instant
    ): Int? {
        (data as? RangedValueComplicationData)?.value?.let { return it.roundToInt() }
        val text = complicationText(data, resources, instant) ?: return null
        return firstInt(text)
    }

    private fun complicationText(
        data: ComplicationData,
        resources: Resources,
        instant: Instant
    ): String? {
        val complicationText = when (data) {
            is ShortTextComplicationData -> data.text
            is LongTextComplicationData -> data.text
            is RangedValueComplicationData -> data.text ?: return data.value.roundToInt().toString()
            else -> null
        } ?: return null
        if (complicationText == ComplicationText.PLACEHOLDER) return null
        return complicationText.getTextAt(resources, instant).toString().trim()
    }

    private fun complicationTitle(
        data: ComplicationData,
        resources: Resources,
        instant: Instant
    ): String? {
        val title = when (data) {
            is ShortTextComplicationData -> data.title
            is LongTextComplicationData -> data.title
            is RangedValueComplicationData -> data.title
            else -> null
        } ?: return null
        if (title == ComplicationText.PLACEHOLDER) return null
        return title.getTextAt(resources, instant).toString().trim()
    }

    private fun firstInt(text: String): Int? {
        val digits = StringBuilder()
        for (ch in text) {
            if (ch.isDigit()) digits.append(ch)
        }
        return digits.toString().toIntOrNull()
    }

    private fun formatGrouped(value: Int): String {
        val raw = value.toString()
        val locale = Locale.getDefault()
        val separator = java.text.DecimalFormatSymbols.getInstance(locale).groupingSeparator
        if (raw.length <= 3) return raw
        val builder = StringBuilder()
        var count = 0
        for (i in raw.length - 1 downTo 0) {
            builder.append(raw[i])
            count++
            if (count == 3 && i != 0) {
                builder.append(separator)
                count = 0
            }
        }
        return builder.reverse().toString()
    }
}

enum class WeatherKind { SUN, PARTLY, CLOUD, RAIN }

private data class ParsedWeather(
    val tempLabel: String,
    val highLowLabel: String,
    val windLabel: String,
    val bearing: Float?,
    val kind: WeatherKind
)

private object WeatherParser {
    private val number = Regex("""-?\d+(?:[.,]\d+)?""")

    fun parse(raw: String): ParsedWeather? {
        val text = raw.replace(',', '.')
        val lower = text.lowercase(Locale.US)
        val tempC = extractTempC(text, lower) ?: return null
        val high = extractLabeled(lower, "h") ?: extractLabeled(lower, "high")
        val low = extractLabeled(lower, "l") ?: extractLabeled(lower, "low")
        val windMs = extractWindMs(lower)
        val gustMs = extractGustMs(lower)
        val bearing = extractBearing(lower)
        val kind = when {
            "rain" in lower || "shower" in lower || "drizzle" in lower -> WeatherKind.RAIN
            "partly" in lower || "cloud sun" in lower -> WeatherKind.PARTLY
            "cloud" in lower || "overcast" in lower -> WeatherKind.CLOUD
            "sun" in lower || "clear" in lower -> WeatherKind.SUN
            else -> WeatherKind.PARTLY
        }
        return ParsedWeather(
            tempLabel = "${tempC.roundToInt()}°C",
            highLowLabel = "H: ${high?.roundToInt()?.toString() ?: "--"}° L: ${low?.roundToInt()?.toString() ?: "--"}°",
            windLabel = buildWindLabel(windMs, gustMs),
            bearing = bearing,
            kind = kind
        )
    }

    private fun extractTempC(text: String, lower: String): Float? {
        val fahrenheit = Regex("""(-?\d+(?:\.\d+)?)\s*°?\s*f\b""").find(lower)
        val celsius = Regex("""(-?\d+(?:\.\d+)?)\s*°?\s*c\b""").find(lower)
        if (celsius != null) return celsius.groupValues[1].toFloat()
        if (fahrenheit != null) {
            val f = fahrenheit.groupValues[1].toFloat()
            return (f - 32f) * 5f / 9f
        }
        val first = number.find(text)?.value?.toFloatOrNull() ?: return null
        return if (first > 45f) (first - 32f) * 5f / 9f else first
    }

    private fun extractLabeled(lower: String, label: String): Float? {
        val match = Regex("""\b$label\s*[:=]?\s*(-?\d+(?:\.\d+)?)""").find(lower) ?: return null
        return match.groupValues[1].toFloatOrNull()
    }

    private fun extractWindMs(lower: String): Float? {
        Regex("""(-?\d+(?:\.\d+)?)\s*m/?s""").find(lower)?.let {
            return it.groupValues[1].toFloat()
        }
        Regex("""(-?\d+(?:\.\d+)?)\s*km/?h""").find(lower)?.let {
            return it.groupValues[1].toFloat() / 3.6f
        }
        Regex("""(-?\d+(?:\.\d+)?)\s*mph""").find(lower)?.let {
            return it.groupValues[1].toFloat() * 0.44704f
        }
        Regex("""(-?\d+(?:\.\d+)?)\s*(?:kn|kt|kts)\b""").find(lower)?.let {
            return it.groupValues[1].toFloat() * 0.514444f
        }
        return null
    }

    private fun extractGustMs(lower: String): Float? {
        val gust = Regex("""(?:gust|g)\s*[:=]?\s*(-?\d+(?:\.\d+)?)\s*(m/?s|km/?h|mph|kn|kt)?""")
            .find(lower) ?: Regex("""\((-?\d+(?:\.\d+)?)\)""").find(lower) ?: return null
        val value = gust.groupValues[1].toFloat()
        val unit = gust.groupValues.getOrNull(2).orEmpty()
        return when {
            unit.startsWith("km") -> value / 3.6f
            unit.startsWith("mph") -> value * 0.44704f
            unit.startsWith("kn") || unit.startsWith("kt") -> value * 0.514444f
            else -> value
        }
    }

    private fun extractBearing(lower: String): Float? {
        Regex("""(?:bearing|dir|wind)\s*[:=]?\s*(-?\d+(?:\.\d+)?)\s*°""").find(lower)?.let {
            return it.groupValues[1].toFloat().mod(360f)
        }
        Regex("""(-?\d+(?:\.\d+)?)\s*°\s*(?:bearing|dir)""").find(lower)?.let {
            return it.groupValues[1].toFloat().mod(360f)
        }
        return null
    }

    private fun buildWindLabel(windMs: Float?, gustMs: Float?): String {
        if (windMs == null) return "-- m/s"
        val speed = windMs.roundToInt().toString()
        return if (gustMs == null) "$speed m/s" else "$speed m/s (${gustMs.roundToInt()})"
    }
}
