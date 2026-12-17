package com.wihub.tv.player

import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitCall
import com.wihub.tv.telemetry.TelemetryReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Best-effort, non-blocking client for fetching crowdsourced credits start timestamps from
 * TheIntroDB v3 API. Uses a derived 3-second timeout client backed by [NetworkModule.catalogClient]
 * and an in-memory 64-entry LRU cache. Never throws on network, HTTP, timeout, or JSON errors.
 */
object CreditsSegmentsClient {

    const val DEFAULT_BASE_URL = "https://api.theintrodb.org"
    private const val REQUEST_TIMEOUT_MS = 3_000L
    private const val MAX_CACHE_ENTRIES = 64
    private const val LOG_TAG = "WiHubCredits"

    private val IMDB_ID_REGEX = Regex("^tt\\d+$", RegexOption.IGNORE_CASE)

    data class CreditsQuery(
        val imdbId: String,
        val season: Int? = null,
        val episode: Int? = null
    ) {
        val cacheKey: String
            get() = if (season != null && episode != null) {
                "${imdbId.lowercase()}:$season:$episode"
            } else {
                imdbId.lowercase()
            }
    }

    private data class CachedEntry(val creditsStartMs: Long?)

    private val lruCache = object : LinkedHashMap<String, CachedEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedEntry>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val httpClient: OkHttpClient by lazy {
        NetworkModule.catalogClient.newBuilder()
            .connectTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    fun clearCache() {
        synchronized(lruCache) {
            lruCache.clear()
        }
    }

    /**
     * Extracts IMDb ID (and season/episode for series) from a WiHub [contentId] such as
     * `"tt0903747:1:1"` or `"tt1234567"`. Returns `null` if the ID is not an IMDb ID or if a
     * series ID lacks valid season/episode numbers.
     */
    fun parseMediaQuery(mediaType: String, contentId: String): CreditsQuery? {
        val trimmed = contentId.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(":")
        val imdbId = parts.firstOrNull()?.trim().orEmpty()
        if (!IMDB_ID_REGEX.matches(imdbId)) return null

        val isSeries = mediaType.equals("series", ignoreCase = true)
        return if (isSeries) {
            val season = parts.getOrNull(1)?.trim()?.toIntOrNull()
            val episode = parts.getOrNull(2)?.trim()?.toIntOrNull()
            if (season == null || episode == null || season < 0 || episode < 0) {
                null
            } else {
                CreditsQuery(imdbId = imdbId.lowercase(), season = season, episode = episode)
            }
        } else {
            CreditsQuery(imdbId = imdbId.lowercase())
        }
    }

    fun buildRequestUrl(query: CreditsQuery, baseUrl: String = DEFAULT_BASE_URL): String {
        val cleanBase = baseUrl.trimEnd('/')
        return if (query.season != null && query.episode != null) {
            "$cleanBase/v3/media?imdb_id=${query.imdbId}&season=${query.season}&episode=${query.episode}"
        } else {
            "$cleanBase/v3/media?imdb_id=${query.imdbId}"
        }
    }

    /**
     * Defensively parses the `credits` array (`[{ start_ms, end_ms }]`) from a TheIntroDB v3
     * response body and returns the first positive `start_ms`, or `null` on any invalid payload.
     */
    fun parseCreditsStartMs(jsonBody: String?): Long? {
        if (jsonBody.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(jsonBody)
            val credits = root.optJSONArray("credits") ?: return null
            for (i in 0 until credits.length()) {
                val seg = credits.optJSONObject(i) ?: continue
                if (seg.isNull("start_ms")) continue
                val startMs = when (val raw = seg.opt("start_ms")) {
                    is Number -> raw.toLong()
                    is String -> raw.trim().toLongOrNull() ?: -1L
                    else -> -1L
                }
                if (startMs > 0L) return startMs
            }
            null
        }.onFailure { err ->
            NetworkModule.safeLogWarn(LOG_TAG, "Credits JSON parse error: ${err.message}")
        }.getOrNull()
    }

    /**
     * Fetches the credits start timestamp in milliseconds for [contentId], returning `null` on
     * missing data, 404, timeout (3s), or any error. Re-throws caller coroutine cancellation.
     */
    suspend fun fetchCreditsStartMs(
        mediaType: String,
        contentId: String,
        baseUrl: String = DEFAULT_BASE_URL
    ): Long? {
        val query = parseMediaQuery(mediaType, contentId) ?: return null
        val key = if (baseUrl == DEFAULT_BASE_URL) query.cacheKey else "$baseUrl|${query.cacheKey}"

        synchronized(lruCache) {
            lruCache[key]?.let { return it.creditsStartMs }
        }

        val request = Request.Builder()
            .url(buildRequestUrl(query, baseUrl))
            .header("Accept", "application/json")
            .build()

        val startedAtMs = System.currentTimeMillis()
        var timedOut = false
        var httpStatus: Int? = null
        var errKind: String? = null
        val result: CachedEntry? = withContext(Dispatchers.IO) {
            withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                try {
                    httpClient.awaitCall(request).use { resp ->
                        httpStatus = resp.code
                        if (resp.code == 404) {
                            return@withTimeoutOrNull CachedEntry(null)
                        }
                        if (!resp.isSuccessful) {
                            errKind = "http_${resp.code}"
                            NetworkModule.safeLogWarn(
                                LOG_TAG,
                                "Credits lookup HTTP ${resp.code} for ${query.cacheKey}"
                            )
                            return@withTimeoutOrNull null
                        }
                        val body = resp.body?.string()
                        CachedEntry(parseCreditsStartMs(body))
                    }
                } catch (tce: TimeoutCancellationException) {
                    timedOut = true
                    errKind = "timeout"
                    null
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    errKind = t.javaClass.simpleName
                    NetworkModule.safeLogWarn(
                        LOG_TAG,
                        "Credits lookup failed (${t.javaClass.simpleName}): ${t.message}"
                    )
                    null
                }
            }
        }
        val latencyMs = (System.currentTimeMillis() - startedAtMs).toInt().coerceAtLeast(0)
        if (result == null && errKind == null) {
            timedOut = true
            errKind = "timeout"
        }
        TelemetryReporter.recordSourceHealth(
            kind = "credits",
            rawTargetHost = baseUrl,
            ok = result != null,
            latencyMs = latencyMs,
            statusCode = httpStatus,
            errorKind = if (result == null) errKind else null,
            itemsCount = if (result?.creditsStartMs != null) 1 else 0
        )

        if (result != null) {
            synchronized(lruCache) {
                lruCache[key] = result
            }
            return result.creditsStartMs
        }
        if (timedOut) {
            NetworkModule.safeLogWarn(LOG_TAG, "Credits lookup timeout (${REQUEST_TIMEOUT_MS}ms) for ${query.cacheKey}")
        }
        return null
    }
}
