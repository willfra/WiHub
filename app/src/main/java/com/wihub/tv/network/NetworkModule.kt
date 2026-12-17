package com.wihub.tv.network

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Process-wide shared OkHttp networking pool for WiHub:
 * - Reuses ONE ConnectionPool with isolated Dispatchers so catalog prefetch / Coil never starve playback or /stream fetches.
 * - Provides a 24 MiB HTTP response cache for catalog/metadata/EPG requests when initialized via [init].
 * - Provides an in-memory [SessionCookieJar] shared between [probeClient] and [playbackClient].
 * - Provides coroutine-cancellable [awaitCall] and [awaitString] extensions so cancelled focus/jobs abort sockets immediately.
 */
object NetworkModule {

    private const val HTTP_CACHE_SIZE_BYTES = 24L * 1024L * 1024L

    @Volatile
    private var httpCache: Cache? = null

    private val sharedPool = ConnectionPool(8, 2, TimeUnit.MINUTES)

    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 40
        maxRequestsPerHost = 10
    }

    private val coilDispatcher = Dispatcher().apply {
        maxRequests = 12
        maxRequestsPerHost = 6
    }

    private val catalogDispatcher = Dispatcher().apply {
        maxRequests = 10
        maxRequestsPerHost = 5
    }

    private val iptvDispatcher = Dispatcher().apply {
        maxRequests = 3
        maxRequestsPerHost = 2
    }

    private val streamDispatcher = Dispatcher().apply {
        maxRequests = 24
        maxRequestsPerHost = 12
    }

    private val playbackDispatcher = Dispatcher().apply {
        maxRequests = 16
        maxRequestsPerHost = 6
    }

    private class SessionCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val now = System.currentTimeMillis()
            val host = url.host.lowercase()
            val list = store.computeIfAbsent(host) { mutableListOf() }
            synchronized(list) {
                list.removeAll { it.expiresAt < now }
                cookies.forEach { incoming ->
                    list.removeAll {
                        it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path
                    }
                    if (incoming.expiresAt >= now) {
                        list.add(incoming)
                    }
                }
                if (list.size > 64) {
                    val excess = list.size - 64
                    repeat(excess) { list.removeAt(0) }
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val host = url.host.lowercase()
            val matched = mutableListOf<Cookie>()
            store.forEach { (domainKey, list) ->
                if (host == domainKey || host.endsWith(".$domainKey")) {
                    synchronized(list) {
                        list.removeAll { it.expiresAt < now }
                        list.forEach { c ->
                            if (c.matches(url)) matched.add(c)
                        }
                    }
                }
            }
            return matched
        }

        fun clear() {
            store.clear()
        }
    }

    private val sessionCookieJar = SessionCookieJar()

    fun clearPlaybackCookies() {
        sessionCookieJar.clear()
    }

    internal fun safeLogWarn(tag: String, message: String) {
        runCatching { android.util.Log.w(tag, message) }
    }

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedPool)
            .dispatcher(sharedDispatcher)
            .build()
    }

    fun init(context: Context) {
        if (httpCache != null) return
        synchronized(this) {
            if (httpCache == null) {
                val dir = File(context.applicationContext.cacheDir, "wihub_http_cache")
                httpCache = runCatching { Cache(dir, HTTP_CACHE_SIZE_BYTES) }.getOrNull()
            }
        }
    }

    val catalogClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dispatcher(catalogDispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(16, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .cache(httpCache)
            .build()
    }

    val streamClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dispatcher(streamDispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .cache(null)
            .build()
    }

    val trailerClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .followRedirects(true)
            .cache(null)
            .build()
    }

    val iptvClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dispatcher(iptvDispatcher)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .cache(null)
            .build()
    }

    val weatherClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .cache(httpCache)
            .build()
    }

    val playbackClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dispatcher(playbackDispatcher)
            .connectTimeout(14, TimeUnit.SECONDS)
            .readTimeout(22, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(sessionCookieJar)
            .cache(null)
            .build()
    }

    val probeClient: OkHttpClient by lazy {
        playbackClient.newBuilder()
            .connectTimeout(2_500, TimeUnit.MILLISECONDS)
            .readTimeout(2_500, TimeUnit.MILLISECONDS)
            .callTimeout(2_500, TimeUnit.MILLISECONDS)
            .build()
    }

    val coilClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dispatcher(coilDispatcher)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .cache(null)
            .build()
    }

    suspend fun OkHttpClient.awaitCall(request: Request): Response =
        suspendCancellableCoroutine { cont ->
            val call = newCall(request)
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        runCatching { response.close() }
                    }
                }
            })
        }

    suspend fun OkHttpClient.awaitString(request: Request, logTag: String = "WiHubNet"): String? {
        return try {
            awaitCall(request).use { resp ->
                if (!resp.isSuccessful) {
                    safeLogWarn(
                        logTag,
                        "HTTP ${resp.code} ${request.url.host}${request.url.encodedPath.take(64)}"
                    )
                    return null
                }
                resp.body?.string()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            safeLogWarn(
                logTag,
                "${t.javaClass.simpleName}: ${t.message} (${request.url.host}${request.url.encodedPath.take(48)})"
            )
            null
        }
    }
}
