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
import org.json.JSONArray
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

    suspend fun fetchRemoteConfig(
        baseUrl: String,
        deviceToken: String
    ): RemoteConfigResponse? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/config")
            .get()
            .header("Authorization", "Bearer $deviceToken")
            .header("Accept", "application/json")
            .build()

        executeJson(req) { statusCode, body ->
            if (statusCode == 401) {
                val errCode = runCatching { JSONObject(body).optString("code") }.getOrDefault("")
                if (errCode == "DEVICE_REVOKED" || errCode == "DEVICE_NOT_FOUND") {
                    return@executeJson RemoteConfigResponse(revoked = true)
                }
                return@executeJson null
            }
            if (statusCode !in 200..299) return@executeJson null
            parseRemoteConfigResponse(body)
        }
    }

    suspend fun pushRemoteConfig(
        baseUrl: String,
        deviceToken: String,
        accountPreferences: JSONObject? = null,
        deviceWallpaper: JSONObject? = null,
        diagnosticsEnabled: Boolean? = null
    ): RemoteConfigResponse? = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            if (accountPreferences != null) put("accountPreferences", accountPreferences)
            if (deviceWallpaper != null) put("deviceWallpaper", deviceWallpaper)
            if (diagnosticsEnabled != null) put("diagnosticsEnabled", diagnosticsEnabled)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/config")
            .put(payload.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $deviceToken")
            .header("Accept", "application/json")
            .build()

        executeJson(req) { statusCode, body ->
            if (statusCode == 401) {
                val errCode = runCatching { JSONObject(body).optString("code") }.getOrDefault("")
                if (errCode == "DEVICE_REVOKED" || errCode == "DEVICE_NOT_FOUND") {
                    return@executeJson RemoteConfigResponse(revoked = true)
                }
                return@executeJson null
            }
            if (statusCode !in 200..299) return@executeJson null
            parseRemoteConfigResponse(body)
        }
    }

    suspend fun downloadPendingDeviceWallpaper(
        baseUrl: String,
        deviceToken: String
    ): PendingWallpaperDownload? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/wallpaper")
            .get()
            .header("Authorization", "Bearer $deviceToken")
            .build()
        try {
            client.awaitCall(req).use { resp ->
                if (resp.code == 204 || resp.code !in 200..299) return@withContext null
                val transferId = resp.header("X-Wallpaper-Transfer-Id")?.trim().orEmpty()
                val bytes = resp.body?.bytes() ?: return@withContext null
                if (transferId.isEmpty() || bytes.size < 128) return@withContext null
                val mime = resp.header("Content-Type")?.trim().orEmpty().ifBlank { "image/webp" }
                PendingWallpaperDownload(transferId = transferId, bytes = bytes, mime = mime)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            NetworkModule.safeLogWarn("WiHubSync", "Wallpaper download error: ${t.message}")
            null
        }
    }

    suspend fun ackDeviceWallpaperDelivery(
        baseUrl: String,
        deviceToken: String,
        transferId: String
    ): Boolean = withContext(Dispatchers.IO) {
        val payload = JSONObject().put("transferId", transferId)
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/wallpaper/ack")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $deviceToken")
            .header("Accept", "application/json")
            .build()
        executeJson(req) { statusCode, _ -> statusCode in 200..299 } == true
    }

    suspend fun syncMediaState(
        baseUrl: String,
        deviceToken: String,
        sinceMs: Long,
        watchProgress: List<SyncWatchProgressRecord>,
        libraryItems: List<SyncLibraryItemRecord>
    ): MediaSyncResponse? = withContext(Dispatchers.IO) {
        val wpArr = JSONArray()
        watchProgress.forEach { w ->
            wpArr.put(JSONObject().apply {
                put("contentId", w.contentId)
                put("mediaType", w.mediaType)
                put("title", w.title)
                put("subtitle", w.subtitle)
                put("backdropUrl", w.backdropUrl)
                put("streamUrl", w.streamUrl)
                put("positionMs", w.positionMs)
                put("durationMs", w.durationMs)
                put("logoUrl", w.logoUrl)
                put("streamLabel", w.streamLabel)
                put("completed", w.completed)
                put("hiddenFromContinue", w.hiddenFromContinue)
                put("sourceManifestUrl", w.sourceManifestUrl)
                put("updatedAtMs", w.updatedAtMs)
                put("deletedAtMs", w.deletedAtMs)
            })
        }
        val libArr = JSONArray()
        libraryItems.forEach { l ->
            libArr.put(JSONObject().apply {
                put("listType", l.listType)
                put("contentId", l.contentId)
                put("mediaType", l.mediaType)
                put("name", l.name)
                put("posterUrl", l.posterUrl)
                put("backgroundUrl", l.backgroundUrl)
                put("releaseInfo", l.releaseInfo)
                put("imdbRating", l.imdbRating)
                put("description", l.description)
                put("logoUrl", l.logoUrl)
                put("sourceManifestUrl", l.sourceManifestUrl)
                put("releasedAt", l.releasedAt)
                put("savedAsUpcoming", l.savedAsUpcoming)
                put("addedAtMs", l.addedAtMs)
                put("updatedAtMs", l.updatedAtMs)
                put("deletedAtMs", l.deletedAtMs)
            })
        }
        val payload = JSONObject().apply {
            put("sinceMs", sinceMs)
            put("watchProgress", wpArr)
            put("libraryItems", libArr)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/sync/media")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $deviceToken")
            .header("Accept", "application/json")
            .build()

        executeJson(req) { statusCode, body ->
            if (statusCode == 401) {
                val errCode = runCatching { JSONObject(body).optString("code") }.getOrDefault("")
                if (errCode == "DEVICE_REVOKED" || errCode == "DEVICE_NOT_FOUND") {
                    return@executeJson MediaSyncResponse(revoked = true)
                }
                return@executeJson null
            }
            if (statusCode !in 200..299) return@executeJson null
            parseMediaSyncResponse(body)
        }
    }

    suspend fun sendTelemetryBatch(
        baseUrl: String,
        deviceToken: String,
        appVersion: String,
        versionCode: Int,
        deviceName: String,
        hardwareCaps: JSONObject?,
        events: List<JSONObject>
    ): TelemetryBatchResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("appVersion", appVersion)
            if (versionCode > 0) put("versionCode", versionCode)
            put("deviceName", deviceName)
            if (hardwareCaps != null) put("hardwareCaps", hardwareCaps)
            val arr = JSONArray()
            events.forEach { arr.put(it) }
            put("events", arr)
        }
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/tv/telemetry")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Authorization", "Bearer $deviceToken")
            .header("Accept", "application/json")
            .build()

        try {
            client.awaitCall(req).use { resp ->
                val raw = resp.body?.string().orEmpty()
                when (resp.code) {
                    in 200..299 -> {
                        val accepted = runCatching { JSONObject(raw).optInt("accepted", events.size) }
                            .getOrDefault(events.size)
                        TelemetryBatchResult(ok = true, accepted = accepted)
                    }
                    429 -> {
                        val retryHeader = resp.header("Retry-After")?.trim()?.toIntOrNull()
                        val retryBody = runCatching { JSONObject(raw).optInt("retryAfterSec", 0) }
                            .getOrDefault(0)
                            .takeIf { it > 0 }
                        TelemetryBatchResult(
                            ok = false,
                            rateLimited = true,
                            retryAfterSec = retryHeader ?: retryBody
                        )
                    }
                    401 -> {
                        val errCode = runCatching { JSONObject(raw).optString("code") }.getOrDefault("")
                        TelemetryBatchResult(
                            ok = false,
                            revoked = errCode == "DEVICE_REVOKED" || errCode == "DEVICE_NOT_FOUND"
                        )
                    }
                    else -> TelemetryBatchResult(ok = false)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            NetworkModule.safeLogWarn("WiHubTelemetry", "Telemetry HTTP error: ${t.javaClass.simpleName}: ${t.message}")
            TelemetryBatchResult(ok = false)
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

    fun parseRemoteConfigResponse(raw: String): RemoteConfigResponse? = runCatching {
        val obj = JSONObject(raw)
        val cfgObj = obj.optJSONObject("config")
        val parsedCfg = if (cfgObj != null) {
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
            val playlists = mutableListOf<RemotePlaylistEntry>()
            val plArr = cfgObj.optJSONArray("playlists")
            if (plArr != null) {
                for (i in 0 until plArr.length()) {
                    val p = plArr.optJSONObject(i) ?: continue
                    val m3u = p.optString("m3uUrl").trim()
                    if (m3u.isNotEmpty()) {
                        playlists.add(
                            RemotePlaylistEntry(
                                name = p.optString("name").trim().ifBlank { "Lista ${i + 1}" },
                                m3uUrl = m3u,
                                epgUrl = p.optString("epgUrl").trim()
                            )
                        )
                    }
                }
            } else {
                val m3u = cfgObj.optString("m3uUrl").trim()
                if (m3u.isNotEmpty()) {
                    playlists.add(
                        RemotePlaylistEntry(
                            name = cfgObj.optString("m3uName").trim().ifBlank { "Minha lista IPTV" },
                            m3uUrl = m3u,
                            epgUrl = cfgObj.optString("epgUrl").trim()
                        )
                    )
                }
            }

            val addons = mutableListOf<RemoteAddonEntry>()
            val adArr = cfgObj.optJSONArray("addons")
            if (adArr != null) {
                for (i in 0 until adArr.length()) {
                    val a = adArr.optJSONObject(i) ?: continue
                    val url = a.optString("manifestUrl").trim()
                    if (url.isNotEmpty()) {
                        addons.add(
                            RemoteAddonEntry(
                                name = a.optString("name").trim().ifBlank { "Fonte ${i + 1}" },
                                manifestUrl = url,
                                enabled = a.optBoolean("enabled", true)
                            )
                        )
                    }
                }
            } else {
                cfgObj.optJSONArray("addonUrls")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val url = arr.optString(i).trim()
                        if (url.isNotEmpty()) {
                            addons.add(RemoteAddonEntry(name = "Fonte ${i + 1}", manifestUrl = url, enabled = true))
                        }
                    }
                }
            }

            RemoteAccountConfig(
                showWeather = cfgObj.optBoolean("showWeather", true),
                weatherCity = city,
                weatherLat = lat.takeIf { it.isFinite() },
                weatherLon = lon.takeIf { it.isFinite() },
                weatherAuto = cfgObj.optBoolean("weatherAuto", city.isEmpty()),
                wallpaperMode = cfgObj.optString("wallpaperMode", "auto").trim(),
                wallpaperId = cfgObj.optString("wallpaperId", "auto").trim().ifBlank { "auto" },
                playlists = playlists,
                addons = addons
            )
        } else {
            null
        }

        val dwObj = obj.optJSONObject("deviceWallpaper")
        val dwMeta = if (dwObj != null) {
            RemoteDeviceWallpaperMeta(
                mode = dwObj.optString("mode", "inherit").trim(),
                wallpaperId = dwObj.optString("wallpaperId", "auto").trim(),
                pendingTransferId = dwObj.optString("pendingTransferId").trim().ifEmpty { null }
                    ?.takeUnless { it == "null" },
                hasPendingImage = dwObj.optBoolean("hasPendingImage", false),
                deliveredAt = dwObj.optString("deliveredAt").trim().ifEmpty { null }
                    ?.takeUnless { it == "null" },
                updatedAt = dwObj.optString("updatedAt").trim().ifEmpty { null }
                    ?.takeUnless { it == "null" }
            )
        } else {
            null
        }

        val rulesObj = obj.optJSONObject("remoteRules")
        val parsedRules = if (rulesObj != null) com.wihub.tv.data.RemoteRules.fromJson(rulesObj) else null

        RemoteConfigResponse(
            config = parsedCfg,
            updatedAt = obj.optString("updatedAt").trim().ifEmpty { null }?.takeUnless { it == "null" },
            deviceWallpaper = dwMeta,
            remoteRules = parsedRules,
            revoked = false
        )
    }.getOrNull()

    fun parseMediaSyncResponse(raw: String): MediaSyncResponse? = runCatching {
        val obj = JSONObject(raw)
        val serverTimeMs = obj.optLong("serverTimeMs", 0L)
        val wpList = mutableListOf<SyncWatchProgressRecord>()
        obj.optJSONArray("watchProgress")?.let { arr ->
            for (i in 0 until arr.length()) {
                val w = arr.optJSONObject(i) ?: continue
                val contentId = w.optString("contentId").trim()
                if (contentId.isEmpty()) continue
                wpList.add(
                    SyncWatchProgressRecord(
                        contentId = contentId,
                        mediaType = w.optString("mediaType", "movie").trim(),
                        title = w.optString("title", ""),
                        subtitle = w.optString("subtitle", ""),
                        backdropUrl = w.optString("backdropUrl", ""),
                        streamUrl = w.optString("streamUrl", ""),
                        positionMs = w.optLong("positionMs", 0L),
                        durationMs = w.optLong("durationMs", 0L),
                        logoUrl = w.optString("logoUrl", ""),
                        streamLabel = w.optString("streamLabel", ""),
                        completed = w.optBoolean("completed", false),
                        hiddenFromContinue = w.optBoolean("hiddenFromContinue", false),
                        sourceManifestUrl = w.optString("sourceManifestUrl", ""),
                        updatedAtMs = w.optLong("updatedAtMs", 0L),
                        deletedAtMs = w.optLong("deletedAtMs", 0L)
                    )
                )
            }
        }
        val libList = mutableListOf<SyncLibraryItemRecord>()
        obj.optJSONArray("libraryItems")?.let { arr ->
            for (i in 0 until arr.length()) {
                val l = arr.optJSONObject(i) ?: continue
                val listType = l.optString("listType").trim()
                val contentId = l.optString("contentId").trim()
                if (listType.isEmpty() || contentId.isEmpty()) continue
                libList.add(
                    SyncLibraryItemRecord(
                        listType = listType,
                        contentId = contentId,
                        mediaType = l.optString("mediaType", "movie").trim(),
                        name = l.optString("name", ""),
                        posterUrl = l.optString("posterUrl", ""),
                        backgroundUrl = l.optString("backgroundUrl", ""),
                        releaseInfo = l.optString("releaseInfo", ""),
                        imdbRating = l.optString("imdbRating", ""),
                        description = l.optString("description", ""),
                        logoUrl = l.optString("logoUrl", ""),
                        sourceManifestUrl = l.optString("sourceManifestUrl", ""),
                        releasedAt = l.optString("releasedAt", ""),
                        savedAsUpcoming = l.optBoolean("savedAsUpcoming", false),
                        addedAtMs = l.optLong("addedAtMs", 0L),
                        updatedAtMs = l.optLong("updatedAtMs", 0L),
                        deletedAtMs = l.optLong("deletedAtMs", 0L)
                    )
                )
            }
        }
        MediaSyncResponse(
            serverTimeMs = serverTimeMs,
            watchProgress = wpList,
            libraryItems = libList,
            revoked = false
        )
    }.getOrNull()
}
