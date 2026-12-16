package com.wihub.tv.billing

import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * HTTP client for the WiHub TV Account & Billing API (`web/app/api/tv/`).
 * Uses a non-cached OkHttp client derived from [NetworkModule] so license/pairing calls are always fresh.
 */
object WiHubAccountClient {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        NetworkModule.streamClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .cache(null)
            .build()
    }

    suspend fun startPairing(
        baseUrl: String,
        deviceHash: String,
        deviceName: String,
        appVersion: String
    ): PairingStartResult? = withContext(Dispatchers.IO) {
        val bodyJson = JSONObject().apply {
            put("deviceHash", deviceHash)
            put("deviceName", deviceName)
            put("appVersion", appVersion)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/pair/start")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .header("Accept", "application/json")
            .build()

        executeJson(req) { _, body -> parsePairingStartJson(body) }
    }

    suspend fun pollPairing(
        baseUrl: String,
        deviceCode: String
    ): PairingPollResult? = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(deviceCode, "UTF-8")
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/pair/poll?deviceCode=$encoded")
            .get()
            .header("Accept", "application/json")
            .build()

        executeJson(req) { code, body ->
            if (code == 404) return@executeJson PairingPollResult(status = "EXPIRED")
            parsePairingPollJson(body)
        }
    }

    suspend fun syncEntitlement(
        baseUrl: String,
        deviceToken: String,
        appVersion: String,
        usage30d: MonthlyUsageStats
    ): EntitlementSyncResult? = withContext(Dispatchers.IO) {
        val bodyJson = JSONObject().apply {
            put("appVersion", appVersion)
            put(
                "usage30d",
                JSONObject().apply {
                    put("titlesWatched30d", usage30d.titlesWatched30d)
                    put("minutesWatched30d", usage30d.minutesWatched30d)
                    put("liveSessions30d", usage30d.liveSessions30d)
                }
            )
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/entitlement")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $deviceToken")
            .header("Accept", "application/json")
            .build()

        executeJson(req) { statusCode, body ->
            if (statusCode == 401) {
                val errCode = runCatching { JSONObject(body).optString("code") }.getOrDefault("")
                if (errCode == "DEVICE_REVOKED" || errCode == "DEVICE_NOT_FOUND") {
                    return@executeJson EntitlementSyncResult(revoked = true)
                }
                return@executeJson null
            }
            if (statusCode !in 200..299) return@executeJson null
            parseEntitlementJson(body)
        }
    }

    private suspend fun <T> executeJson(request: Request, parser: (Int, String) -> T?): T? {
        return try {
            client.awaitCall(request).use { resp ->
                val raw = resp.body?.string().orEmpty()
                parser(resp.code, raw)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            NetworkModule.safeLogWarn("WiHubBilling", "HTTP error: ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    // -------------------------------------------------------------------------
    // Pure JSON parsers (unit-testable on JVM without network)
    // -------------------------------------------------------------------------

    fun parsePairingStartJson(raw: String): PairingStartResult? = runCatching {
        val obj = JSONObject(raw)
        val deviceCode = obj.optString("deviceCode").trim()
        val userCode = obj.optString("userCode").trim()
        val qrUrl = obj.optString("qrUrl").trim()
        if (deviceCode.isEmpty() || userCode.isEmpty() || qrUrl.isEmpty()) return null
        PairingStartResult(
            deviceCode = deviceCode,
            userCode = userCode,
            qrUrl = qrUrl,
            shortActivateUrl = obj.optString("shortActivateUrl").trim().ifEmpty { qrUrl },
            expiresAtMs = obj.optLong("expiresAtMs", System.currentTimeMillis() + 10 * 60 * 1000L),
            pollIntervalSec = obj.optInt("pollIntervalSec", 3).coerceIn(2, 15)
        )
    }.getOrNull()

    fun parsePairingPollJson(raw: String): PairingPollResult? = runCatching {
        val obj = JSONObject(raw)
        val status = obj.optString("status").trim().uppercase()
        if (status.isEmpty()) return null
        val cfgObj = obj.optJSONObject("initialConfig")
        val initialConfig = if (cfgObj != null) {
            val city = cfgObj.optString("weatherCity").trim()
                .ifEmpty { cfgObj.optString("cityName").trim() }
            val lat = when {
                cfgObj.has("weatherLat") && !cfgObj.isNull("weatherLat") -> cfgObj.optDouble("weatherLat")
                cfgObj.has("latitude") && !cfgObj.isNull("latitude") -> cfgObj.optDouble("latitude")
                else -> Double.NaN
            }
            val lon = when {
                cfgObj.has("weatherLon") && !cfgObj.isNull("weatherLon") -> cfgObj.optDouble("weatherLon")
                cfgObj.has("longitude") && !cfgObj.isNull("longitude") -> cfgObj.optDouble("longitude")
                else -> Double.NaN
            }
            val weatherAuto = if (cfgObj.has("weatherAuto") && !cfgObj.isNull("weatherAuto")) {
                cfgObj.optBoolean("weatherAuto")
            } else {
                null
            }
            val uiScale = if (cfgObj.has("uiScalePercent") && !cfgObj.isNull("uiScalePercent")) {
                cfgObj.optInt("uiScalePercent", -1).takeIf { it > 0 }
            } else {
                null
            }
            val addonUrls = mutableListOf<String>()
            cfgObj.optJSONArray("addonUrls")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val url = arr.optString(i).trim()
                    if (url.isNotEmpty() && url !in addonUrls) {
                        addonUrls.add(url)
                    }
                }
            }
            InitialRemoteConfig(
                weatherCity = city,
                weatherLat = lat.takeIf { it.isFinite() },
                weatherLon = lon.takeIf { it.isFinite() },
                weatherAuto = weatherAuto,
                wallpaperMode = cfgObj.optString("wallpaperMode").trim(),
                wallpaperId = cfgObj.optString("wallpaperId").trim(),
                uiScalePercent = uiScale,
                m3uUrl = cfgObj.optString("m3uUrl").trim(),
                m3uName = cfgObj.optString("m3uName").trim(),
                epgUrl = cfgObj.optString("epgUrl").trim(),
                addonUrls = addonUrls
            )
        } else {
            null
        }
        val trialGranted = if (obj.has("trialGranted") && !obj.isNull("trialGranted")) {
            obj.optBoolean("trialGranted", true)
        } else {
            true
        }
        val trialDenialReason = if (obj.has("trialDenialReason") && !obj.isNull("trialDenialReason")) {
            obj.optString("trialDenialReason").trim().ifEmpty { null }
        } else {
            null
        }
        PairingPollResult(
            status = status,
            deviceId = obj.optString("deviceId").trim(),
            deviceToken = obj.optString("deviceToken").trim(),
            email = obj.optString("email").trim(),
            licenseToken = obj.optString("licenseToken").trim(),
            initialConfig = initialConfig,
            trialGranted = trialGranted,
            trialDenialReason = trialDenialReason
        )
    }.getOrNull()

    fun parseEntitlementJson(raw: String): EntitlementSyncResult? = runCatching {
        val obj = JSONObject(raw)
        val licenseToken = obj.optString("licenseToken").trim()
        if (licenseToken.isEmpty()) return null
        EntitlementSyncResult(
            serverTimeMs = obj.optLong("serverTimeMs", 0L),
            licenseToken = licenseToken,
            email = obj.optString("email").trim(),
            supportShortUrl = obj.optString("supportShortUrl").trim(),
            economy = EconomySummary.fromJson(obj.optJSONObject("economy")),
            revoked = false
        )
    }.getOrNull()
}
