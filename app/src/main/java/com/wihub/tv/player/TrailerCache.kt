package com.wihub.tv.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.wihub.tv.telemetry.EventThrottleGuard
import com.wihub.tv.telemetry.TelemetryReporter
import java.io.File

/**
 * Shared LRU Media3 SimpleCache (64 MiB) for inline & fullscreen trailers.
 * Normalizes volatile signature/token query parameters for cache hits while still
 * sending the full signed URL upstream and evicting entries automatically on HTTP 401/403.
 */
@OptIn(UnstableApi::class)
object TrailerCache {

    private const val TAG = "TrailerCache"
    private const val MAX_CACHE_BYTES = 64L * 1024L * 1024L
    private val cacheErrorThrottle = EventThrottleGuard(5 * 60_000L)

    private val DM_SEC_PATH_REGEX = Regex("""/sec2\([^)]+\)/""")

    private val VOLATILE_QUERY_PARAMS = setOf(
        "auth", "token", "sec", "expires", "exp", "signature", "sig",
        "policy", "key-pair-id", "hdnts", "hmac", "verify", "e", "h"
    )

    @Volatile
    private var cacheInstance: SimpleCache? = null
    private val cacheLock = Any()

    val cacheKeyFactory: CacheKeyFactory = CacheKeyFactory { dataSpec ->
        dataSpec.key ?: normalizeCacheKey(dataSpec.uri.toString())
    }

    fun getCache(context: Context): SimpleCache? {
        cacheInstance?.let { return it }
        synchronized(cacheLock) {
            cacheInstance?.let { return it }
            val appCtx = context.applicationContext
            val created = runCatching {
                val dir = File(appCtx.cacheDir, "media_trailers")
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
                val dbProvider = StandaloneDatabaseProvider(appCtx)
                SimpleCache(dir, evictor, dbProvider)
            }.onFailure { err ->
                runCatching { Log.w(TAG, "SimpleCache init failed: ${err.message}") }
                if (cacheErrorThrottle.tryAcquire("init")) {
                    TelemetryReporter.recordSourceHealth(
                        kind = "trailer",
                        rawTargetHost = "trailer_cache",
                        ok = false,
                        errorKind = "cache_init_${err.javaClass.simpleName}".take(80)
                    )
                }
            }.getOrNull()
            cacheInstance = created
            return created
        }
    }

    fun createDataSourceFactory(
        context: Context,
        userAgent: String,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 8_000
    ): DataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(connectTimeoutMs)
            .setReadTimeoutMs(readTimeoutMs)
        if (headers.isNotEmpty()) {
            httpFactory.setDefaultRequestProperties(headers)
        }
        val cache = getCache(context) ?: return httpFactory
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(httpFactory)
            .setCacheKeyFactory(cacheKeyFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun evictUrl(rawUrl: String) {
        val cache = cacheInstance ?: return
        if (rawUrl.isBlank()) return
        val key = normalizeCacheKey(rawUrl)
        runCatching { cache.removeResource(key) }.onFailure { err ->
            runCatching { Log.w(TAG, "SimpleCache evict failed: ${err.message}") }
            if (cacheErrorThrottle.tryAcquire("evict")) {
                TelemetryReporter.recordSourceHealth(
                    kind = "trailer",
                    rawTargetHost = "trailer_cache",
                    ok = false,
                    errorKind = "cache_evict_${err.javaClass.simpleName}".take(80)
                )
            }
        }
    }

    /**
     * Pure Kotlin cache-key normalizer (100% JVM unit-testable):
     * Strips volatile signed query parameters while keeping scheme://host/path and stable params.
     */
    fun normalizeCacheKey(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val qIdx = trimmed.indexOf('?')
        if (qIdx < 0) {
            return trimmed.substringBefore('#').replace(DM_SEC_PATH_REGEX, "/sec2/")
        }
        val base = trimmed.substring(0, qIdx).replace(DM_SEC_PATH_REGEX, "/sec2/")
        val query = trimmed.substring(qIdx + 1).substringBefore('#')
        if (query.isBlank()) return base

        val stableParams = query.split('&')
            .mapNotNull { pair ->
                if (pair.isBlank()) return@mapNotNull null
                val eq = pair.indexOf('=')
                val name = (if (eq >= 0) pair.substring(0, eq) else pair).trim()
                val low = name.lowercase()
                if (low.isEmpty() || low in VOLATILE_QUERY_PARAMS || low.startsWith("x-amz-")) {
                    null
                } else {
                    name to (if (eq >= 0) pair.substring(eq + 1) else "")
                }
            }
            .sortedBy { it.first.lowercase() }

        return if (stableParams.isEmpty()) {
            base
        } else {
            val encoded = stableParams.joinToString("&") { (k, v) ->
                if (v.isEmpty()) k else "$k=$v"
            }
            "$base?$encoded"
        }
    }

    @Suppress("unused")
    private fun uriOrNull(raw: String): Uri? = runCatching { Uri.parse(raw) }.getOrNull()
}
