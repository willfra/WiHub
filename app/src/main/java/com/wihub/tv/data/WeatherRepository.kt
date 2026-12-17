package com.wihub.tv.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.wihub.tv.telemetry.EventThrottleGuard
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

enum class WeatherIconType { SUN, CLOUD, RAIN }

data class WeatherSnapshot(
    val temperatureC: Int,
    val description: String,
    val icon: WeatherIconType,
    val cityName: String,
    val fetchedAtMs: Long
)

data class CitySearchResult(
    val name: String,
    val region: String,
    val latitude: Double,
    val longitude: Double
)

object WeatherCodeMapper {
    fun map(wmoCode: Int): Pair<String, WeatherIconType> = when (wmoCode) {
        0 -> "Céu limpo" to WeatherIconType.SUN
        1 -> "Predominantemente limpo" to WeatherIconType.SUN
        2 -> "Parcialmente nublado" to WeatherIconType.CLOUD
        3 -> "Nublado" to WeatherIconType.CLOUD
        45, 48 -> "Neblina" to WeatherIconType.CLOUD
        51, 53, 55, 56, 57 -> "Garoa" to WeatherIconType.RAIN
        61, 63, 65, 66, 67 -> "Chuva" to WeatherIconType.RAIN
        71, 73, 75, 77 -> "Neve" to WeatherIconType.CLOUD
        80, 81, 82 -> "Pancadas de chuva" to WeatherIconType.RAIN
        95, 96, 99 -> "Tempestade" to WeatherIconType.RAIN
        else -> "Tempo estável" to WeatherIconType.CLOUD
    }
}

class WeatherRepository(private val context: Context) {
    private val cacheFile: File
        get() = File(context.cacheDir, "weather_cache.json")

    suspend fun getWeather(config: WiHubConfig, forceRefresh: Boolean = false): WeatherSnapshot? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!forceRefresh && cacheFile.exists()) {
                runCatching {
                    val cached = JSONObject(cacheFile.readText())
                    val age = now - cached.optLong("fetchedAtMs", 0L)
                    if (age < 30 * 60 * 1000L && cached.optString("cityName") == config.cityName) {
                        val (desc, icon) = WeatherCodeMapper.map(cached.optInt("code", 2))
                        return@withContext WeatherSnapshot(
                            temperatureC = cached.optInt("temp", 22),
                            description = desc,
                            icon = icon,
                            cityName = config.cityName,
                            fetchedAtMs = cached.optLong("fetchedAtMs", now)
                        )
                    }
                }
            }

            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code&timezone=auto",
                config.latitude,
                config.longitude
            )
            try {
                val req = Request.Builder().url(url).header("User-Agent", "WiHub/0.1").build()
                with(com.wihub.tv.network.NetworkModule) { weatherClient.awaitCall(req) }.use { resp ->
                    if (!resp.isSuccessful) {
                        reportWeatherErrorThrottled("open-meteo.com", statusCode = resp.code, errorClass = "http_${resp.code}")
                        return@withContext null
                    }
                    val body = resp.body?.string() ?: return@withContext null
                    val current = JSONObject(body).getJSONObject("current")
                    val temp = current.getDouble("temperature_2m").roundToInt()
                    val code = current.getInt("weather_code")
                    val (desc, icon) = WeatherCodeMapper.map(code)

                    val cacheObj = JSONObject().apply {
                        put("cityName", config.cityName)
                        put("temp", temp)
                        put("code", code)
                        put("fetchedAtMs", now)
                    }
                    cacheFile.writeText(cacheObj.toString())

                    WeatherSnapshot(
                        temperatureC = temp,
                        description = desc,
                        icon = icon,
                        cityName = config.cityName,
                        fetchedAtMs = now
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                reportWeatherErrorThrottled("open-meteo.com", statusCode = null, errorClass = t.javaClass.simpleName)
                null
            }
        }

    suspend fun searchCities(query: String): List<CitySearchResult> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.length < 2) return@withContext emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=pt&format=json"
        try {
            val req = Request.Builder().url(url).header("User-Agent", "WiHub/0.1").build()
            with(com.wihub.tv.network.NetworkModule) { weatherClient.awaitCall(req) }.use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string() ?: return@withContext emptyList()
                val arr = JSONObject(body).optJSONArray("results") ?: return@withContext emptyList()
                val list = mutableListOf<CitySearchResult>()
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val admin = item.optString("admin1", "")
                    val country = item.optString("country_code", "")
                    val region = listOf(admin, country).filter { it.isNotBlank() }.joinToString(", ")
                    list.add(
                        CitySearchResult(
                            name = item.getString("name"),
                            region = region,
                            latitude = item.getDouble("latitude"),
                            longitude = item.getDouble("longitude")
                        )
                    )
                }
                list
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun detectAutomaticLocation(): CitySearchResult? = withContext(Dispatchers.IO) {
        // 1. Try Android LocationManager if user granted ACCESS_COARSE_LOCATION
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            runCatching {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                val providers = listOf(
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER,
                    LocationManager.GPS_PROVIDER
                )
                val loc = providers.firstNotNullOfOrNull { p ->
                    runCatching { lm?.getLastKnownLocation(p) }.getOrNull()
                }
                if (loc != null) {
                    val city = runCatching {
                        @Suppress("DEPRECATION")
                        val addrs = Geocoder(context, Locale("pt", "BR")).getFromLocation(loc.latitude, loc.longitude, 1)
                        val a = addrs?.firstOrNull()
                        a?.locality ?: a?.subAdminArea ?: a?.adminArea
                    }.getOrNull().orEmpty()
                    if (city.isNotBlank()) {
                        return@withContext CitySearchResult(
                            name = city,
                            region = "BR",
                            latitude = loc.latitude,
                            longitude = loc.longitude
                        )
                    }
                }
            }
        }

        // 2. Graceful network city fallback for Ethernet/Android TVs without GPS hardware
        try {
            val req = Request.Builder()
                .url("https://ipwho.is/")
                .header("User-Agent", "WiHub/1.12")
                .build()
            with(com.wihub.tv.network.NetworkModule) { weatherClient.awaitCall(req) }.use { resp ->
                if (!resp.isSuccessful) {
                    reportWeatherErrorThrottled("ipwho.is", statusCode = resp.code, errorClass = "http_${resp.code}")
                    return@withContext null
                }
                val obj = JSONObject(resp.body?.string() ?: return@withContext null)
                if (!obj.optBoolean("success", true)) {
                    reportWeatherErrorThrottled("ipwho.is", statusCode = resp.code, errorClass = "api_success_false")
                    return@withContext null
                }
                val city = obj.optString("city").trim()
                val region = obj.optString("region_code").trim()
                val lat = obj.optDouble("latitude", Double.NaN)
                val lon = obj.optDouble("longitude", Double.NaN)
                if (city.isNotBlank() && !lat.isNaN() && !lon.isNaN()) {
                    CitySearchResult(city, region, lat, lon)
                } else null
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            reportWeatherErrorThrottled("ipwho.is", statusCode = null, errorClass = t.javaClass.simpleName)
            null
        }
    }

    private fun reportWeatherErrorThrottled(provider: String, statusCode: Int?, errorClass: String) {
        if (!weatherErrorThrottle.tryAcquire(provider)) return
        TelemetryReporter.recordEvent(
            "weather_error",
            JSONObject().apply {
                put("provider", provider.take(48))
                if (statusCode != null) put("statusCode", statusCode)
                put("errorClass", errorClass.take(64))
            }
        )
    }

    companion object {
        private val weatherErrorThrottle = EventThrottleGuard(15L * 60L * 1000L)
    }
}
