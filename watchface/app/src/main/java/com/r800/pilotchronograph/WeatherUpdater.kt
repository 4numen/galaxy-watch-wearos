package com.r800.pilotchronograph

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Fetches current weather at most once every 30 minutes.
 * Google's weather complication only supplies temperature and condition text,
 * so wind speed, gusts, bearing, and daily high/low come from this cache.
 */
object WeatherUpdater {
    private const val SUCCESS_INTERVAL_MS = 30L * 60L * 1000L
    private const val RETRY_INTERVAL_MS = 5L * 60L * 1000L
    private const val PREFS = "pilot_face"
    private const val KEY_LAT = "weather_lat"
    private const val KEY_LON = "weather_lon"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var inFlight = false
    @Volatile private var lastAttemptMs = 0L
    @Volatile private var lastSuccessMs = 0L

    fun refreshIfNeeded(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (inFlight) return
        if (lastSuccessMs != 0L && now - lastSuccessMs < SUCCESS_INTERVAL_MS) return
        if (lastAttemptMs != 0L && now - lastAttemptMs < RETRY_INTERVAL_MS) return
        lastAttemptMs = now
        inFlight = true
        executor.execute {
            val fetched = runCatching { fetch(app) }.getOrNull()
            mainHandler.post {
                inFlight = false
                if (fetched != null) {
                    lastSuccessMs = System.currentTimeMillis()
                    FaceTelemetry.applyFetchedWeather(fetched)
                }
            }
        }
    }

    private fun fetch(context: Context): FetchedWeather? {
        val coords = resolveCoordinates(context) ?: return null
        val url = URL(
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=${coords.first}&longitude=${coords.second}" +
                "&current=temperature_2m,weather_code,wind_speed_10m,wind_direction_10m,wind_gusts_10m" +
                "&daily=temperature_2m_max,temperature_2m_min" +
                "&wind_speed_unit=ms&timezone=auto&forecast_days=1"
        )
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parse(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun resolveCoordinates(context: Context): Pair<Double, Double>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            var best: Location? = null
            for (provider in listOf(
                "fused",
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER,
                LocationManager.GPS_PROVIDER
            )) {
                val location = try {
                    manager.getLastKnownLocation(provider)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (best == null || location.time > best.time) best = location
            }
            if (best != null) {
                prefs.edit()
                    .putString(KEY_LAT, best.latitude.toString())
                    .putString(KEY_LON, best.longitude.toString())
                    .apply()
                return best.latitude to best.longitude
            }
        }
        val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull()
        val lon = prefs.getString(KEY_LON, null)?.toDoubleOrNull()
        return if (lat != null && lon != null) lat to lon else null
    }

    private fun parse(body: String): FetchedWeather? {
        val root = JSONObject(body)
        val current = root.optJSONObject("current") ?: return null
        if (!current.has("temperature_2m")) return null
        val tempC = current.getDouble("temperature_2m").toFloat()
        val windMs = current.optDouble("wind_speed_10m", Double.NaN).toFloat()
        val gustMs = current.optDouble("wind_gusts_10m", Double.NaN).toFloat()
        val bearing = current.optDouble("wind_direction_10m", Double.NaN).toFloat()
        val code = current.optInt("weather_code", 2)
        val daily = root.optJSONObject("daily")
        val high = daily?.optJSONArray("temperature_2m_max")?.optDouble(0, Double.NaN)?.toFloat()
        val low = daily?.optJSONArray("temperature_2m_min")?.optDouble(0, Double.NaN)?.toFloat()
        val hasWind = !windMs.isNaN()
        val hasBearing = !bearing.isNaN()
        return FetchedWeather(
            tempLabel = "${tempC.roundToInt()}°C",
            highLowLabel = "H: ${formatDegree(high)} L: ${formatDegree(low)}",
            windLabel = if (hasWind) buildWindLabel(windMs, gustMs) else "-- m/s",
            bearing = if (hasBearing) ((bearing % 360f) + 360f) % 360f else null,
            kind = kindFor(code)
        )
    }

    private fun formatDegree(value: Float?): String {
        return if (value == null || value.isNaN()) "--°" else "${value.roundToInt()}°"
    }

    private fun buildWindLabel(windMs: Float, gustMs: Float): String {
        val speed = windMs.roundToInt().toString()
        return if (gustMs.isNaN()) "$speed m/s" else "$speed m/s (${gustMs.roundToInt()})"
    }

    private fun kindFor(code: Int): WeatherKind {
        return when (code) {
            0 -> WeatherKind.SUN
            1, 2 -> WeatherKind.PARTLY
            in 51..67, in 80..82, in 95..99 -> WeatherKind.RAIN
            3, 45, 48 -> WeatherKind.CLOUD
            else -> WeatherKind.CLOUD
        }
    }
}

data class FetchedWeather(
    val tempLabel: String,
    val highLowLabel: String,
    val windLabel: String,
    val bearing: Float?,
    val kind: WeatherKind
)
