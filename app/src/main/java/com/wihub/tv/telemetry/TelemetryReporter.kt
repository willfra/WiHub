package com.wihub.tv.telemetry

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.wihub.tv.billing.AccountSessionStore
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.TelemetryBatchResult
import com.wihub.tv.billing.WiHubAccountClient
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

/**
 * Pure, JVM-testable circular JSONL event buffer (strictly bounded at 200 events / 128 KB)
 * designed for 1 GB RAM Android TV devices.
 */
class TelemetryBufferStore(
    private val storageDir: File,
    private val maxEvents: Int = MAX_BUFFERED_EVENTS,
    private val maxBytes: Int = MAX_BUFFER_BYTES
) {
    val telemetryFile: File
        get() = File(storageDir, TELEMETRY_FILE_NAME)

    val pendingCrashFile: File
        get() = File(storageDir, PENDING_CRASH_FILE_NAME)

    @Synchronized
    fun append(eventJson: JSONObject): Boolean {
        return runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            val lines = readLinesLocked().toMutableList()
            val encoded = eventJson.toString()
            if (encoded.toByteArray(Charsets.UTF_8).size > MAX_SINGLE_EVENT_BYTES) {
                return false
            }
            lines.add(encoded)
            trimToBounds(lines)
            writeLinesLocked(lines)
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun peekBatch(maxCount: Int = MAX_BATCH_SEND_SIZE): List<JSONObject> {
        val lines = readLinesLocked()
        if (lines.isEmpty()) return emptyList()
        val out = ArrayList<JSONObject>(minOf(lines.size, maxCount))
        for (line in lines) {
            if (out.size >= maxCount) break
            runCatching { JSONObject(line) }.getOrNull()?.let { out.add(it) }
        }
        return out
    }

    @Synchronized
    fun dropFirst(count: Int) {
        if (count <= 0) return
        runCatching {
            val lines = readLinesLocked()
            if (lines.size <= count) {
                telemetryFile.delete()
            } else {
                writeLinesLocked(lines.drop(count))
            }
        }
    }

    @Synchronized
    fun count(): Int = readLinesLocked().size

    @Synchronized
    fun wipeAll() {
        runCatching { telemetryFile.delete() }
        runCatching { File(storageDir, "$TELEMETRY_FILE_NAME.tmp").delete() }
        runCatching { pendingCrashFile.delete() }
        runCatching { File(storageDir, "$PENDING_CRASH_FILE_NAME.tmp").delete() }
    }

    private fun readLinesLocked(): List<String> {
        if (!telemetryFile.exists()) return emptyList()
        return runCatching {
            telemetryFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun trimToBounds(lines: MutableList<String>) {
        while (lines.size > maxEvents) {
            lines.removeAt(0)
        }
        var totalBytes = lines.sumOf { it.toByteArray(Charsets.UTF_8).size + 1 }
        while (totalBytes > maxBytes && lines.size > 1) {
            val removed = lines.removeAt(0)
            totalBytes -= (removed.toByteArray(Charsets.UTF_8).size + 1)
        }
    }

    private fun writeLinesLocked(lines: List<String>) {
        val tmp = File(storageDir, "$TELEMETRY_FILE_NAME.tmp")
        tmp.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
        if (!tmp.renameTo(telemetryFile)) {
            telemetryFile.writeText(lines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val TELEMETRY_FILE_NAME = "wihub_telemetry.jsonl"
        const val PENDING_CRASH_FILE_NAME = "pending_crash.json"
        const val MAX_BUFFERED_EVENTS = 200
        const val MAX_BUFFER_BYTES = 128 * 1024
        const val MAX_BATCH_SEND_SIZE = 50
        const val MAX_SINGLE_EVENT_BYTES = 24 * 1024
    }
}

/**
 * First-party, ultra-lightweight telemetry reporter (<200 KB RAM overhead).
 * - Strictly sanitizes private/custom URLs to `"custom_host"` before writing to disk.
 * - Respects user opt-out (`diagnosticsEnabled = false`), wiping local buffers immediately.
 * - Handles HTTP 429 with `Retry-After` or exponential backoff so a TV never floods the backend.
 */
object TelemetryReporter {

    private const val TAG = "WiHubTelemetry"
    private const val AUTO_FLUSH_INTERVAL_MS = 5 * 60_000L
    private const val MIN_FLUSH_GAP_MS = 15_000L
    private const val BASE_BACKOFF_MS = 60_000L
    private const val MAX_BACKOFF_MS = 15 * 60_000L

    private val PRIVATE_IPV4_RE = Regex(
        """^(10\.|127\.|169\.254\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|0\.0\.0\.0)"""
    )

    private val KNOWN_PUBLIC_ADDON_HOSTS = setOf(
        "fenixflix.fenixhub.online",
        "iracemaflix-addon.eu.cc",
        "27a5b2bfe3c0-stremio-brazilian-addon.baby-beamup.club",
        "1fe84bc728af-imdb-catalogs.baby-beamup.club",
        "v3-cinemeta.strem.io",
        "opensubtitles-v3.strem.io",
        "api.graphql.imdb.com",
        "api.theintrodb.org",
        "api.dailymotion.com",
        "www.dailymotion.com"
    )

    private val KNOWN_PUBLIC_PLAYLIST_URLS: Set<String> by lazy {
        WiHubConfig.DEFAULT_PLAYLISTS.map { it.m3uUrl.trim().lowercase() }.toSet()
    }

    private val KNOWN_PUBLIC_ADDON_URLS: Set<String> by lazy {
        (WiHubConfig.DEFAULT_ADDONS.map { it.manifestUrl.trim().lowercase() } +
            WiHubConfig.LEGACY_FENIXFLIX_MANIFEST_URL.lowercase()).toSet()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var bufferStore: TelemetryBufferStore? = null

    @Volatile
    private var enabled: Boolean = true

    @Volatile
    private var pendingHardwareCaps: JSONObject? = null

    @Volatile
    private var lastFlushAttemptMs: Long = 0L

    @Volatile
    private var nextAllowedFlushAtMs: Long = 0L

    @Volatile
    private var consecutiveRateLimits: Int = 0

    @Volatile
    private var isFlushing: Boolean = false

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (bufferStore == null) {
            bufferStore = TelemetryBufferStore(ctx.filesDir)
        }
        val cfg = runCatching { WiHubConfigStore(ctx).load() }.getOrDefault(WiHubConfig())
        enabled = cfg.diagnosticsEnabled
        if (!enabled) {
            wipeLocalBuffers()
        }
    }

    fun isEnabled(): Boolean = enabled

    /**
     * Toggles diagnostic collection. Turning it OFF immediately wipes both
     * `wihub_telemetry.jsonl` and `pending_crash.json` from local storage.
     */
    fun setEnabled(enable: Boolean, context: Context? = null) {
        enabled = enable
        if (!enable) {
            wipeLocalBuffers()
            CrashAndExitMonitor.clearPending(context ?: appContext)
        } else {
            context?.let { init(it) }
        }
    }

    fun wipeLocalBuffers() {
        pendingHardwareCaps = null
        bufferStore?.wipeAll()
    }

    fun attachHardwareCapsForNextFlush(capsJson: JSONObject) {
        if (!enabled) return
        pendingHardwareCaps = capsJson
    }

    fun isCustomAddonUrl(manifestUrl: String): Boolean {
        val clean = manifestUrl.trim().lowercase()
        if (clean.isEmpty()) return false
        if (clean in KNOWN_PUBLIC_ADDON_URLS) return false
        val host = extractRawHost(clean)
        return host !in KNOWN_PUBLIC_ADDON_HOSTS
    }

    fun isCustomPlaylistUrl(m3uUrl: String): Boolean {
        val clean = m3uUrl.trim().lowercase()
        if (clean.isEmpty()) return false
        return clean !in KNOWN_PUBLIC_PLAYLIST_URLS
    }

    /**
     * Extracts a safe public hostname (no credentials, path, port or query params).
     * Private LAN IPs and user-configured private sources collapse strictly to `"custom_host"`.
     */
    fun sanitizeHost(rawUrlOrHost: String?, isUserCustom: Boolean = false): String {
        if (isUserCustom) return "custom_host"
        val trimmed = rawUrlOrHost?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (trimmed.equals("custom_host", ignoreCase = true)) return "custom_host"

        // Bare server key / hostname token without protocol or slash
        if (Regex("""^[a-zA-Z0-9][a-zA-Z0-9._-]{0,119}$""").matches(trimmed) && !trimmed.contains("@")) {
            val low = trimmed.lowercase()
            return if (isPrivateOrLocalHost(low)) "custom_host" else low
        }

        val host = extractRawHost(trimmed)
        if (host.isEmpty()) return ""
        return if (isPrivateOrLocalHost(host)) "custom_host" else host.take(120)
    }

    internal fun extractRawHost(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val candidate = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return runCatching {
            val uri = URI(candidate)
            val host = uri.host?.lowercase()?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
            host
        }.getOrDefault("")
    }

    private fun isPrivateOrLocalHost(host: String): Boolean {
        val low = host.trim().lowercase()
        if (low.isEmpty()) return true
        if (low == "localhost" || low.endsWith(".local") || low.endsWith(".lan") || low.endsWith(".internal")) {
            return true
        }
        if (PRIVATE_IPV4_RE.containsMatchIn(low)) return true
        if (low == "::1" || low.startsWith("fe80:") || low.startsWith("fc") || low.startsWith("fd")) {
            return true
        }
        return false
    }

    fun recordEvent(eventType: String, payload: JSONObject, occurredAtMs: Long = System.currentTimeMillis()) {
        if (!enabled) return
        val store = bufferStore ?: return
        val cleanType = eventType.trim().lowercase().take(48)
        if (cleanType.isEmpty()) return
        val envelope = JSONObject().apply {
            put("eventType", cleanType)
            put("occurredAtMs", occurredAtMs)
            put("payload", payload)
        }
        scope.launch {
            if (!enabled) return@launch
            store.append(envelope)
            val now = System.currentTimeMillis()
            if (store.count() >= 25 || (lastFlushAttemptMs > 0L && now - lastFlushAttemptMs >= AUTO_FLUSH_INTERVAL_MS)) {
                flushInternal(force = false)
            }
        }
    }

    fun recordMissingSource(
        contentId: String,
        title: String,
        mediaType: String,
        reason: String,
        addonsTried: List<String> = emptyList(),
        sourcesCount: Int = 0
    ) {
        if (!enabled || contentId.isBlank()) return
        val payload = JSONObject().apply {
            put("contentId", contentId.take(120))
            put("title", title.take(200))
            put("mediaType", mediaType.ifBlank { "movie" }.take(32))
            put("reason", reason.take(48))
            put("addonsTried", JSONArray(addonsTried.map { sanitizeHost(it) }.filter { it.isNotEmpty() }.distinct()))
            put("sourcesCount", sourcesCount.coerceAtLeast(0))
        }
        recordEvent("missing_source", payload)
    }

    fun recordSourceHealth(
        kind: String,
        rawTargetHost: String,
        ok: Boolean,
        latencyMs: Int? = null,
        statusCode: Int? = null,
        errorKind: String? = null,
        itemsCount: Int? = null,
        isUserCustomHost: Boolean = false
    ) {
        if (!enabled) return
        val safeHost = sanitizeHost(rawTargetHost, isUserCustom = isUserCustomHost)
        if (safeHost.isEmpty()) return
        val payload = JSONObject().apply {
            put("kind", kind.take(32))
            put("targetHost", safeHost)
            put("isUserCustomHost", isUserCustomHost)
            put("ok", ok)
            if (latencyMs != null) put("latencyMs", latencyMs.coerceIn(0, 180_000))
            if (statusCode != null) put("statusCode", statusCode.coerceIn(0, 999))
            if (!errorKind.isNullOrBlank()) put("errorKind", errorKind.take(80))
            if (itemsCount != null) put("itemsCount", itemsCount.coerceAtLeast(0))
        }
        recordEvent("source_health", payload)
    }

    fun recordCrashReport(
        kind: String,
        exceptionClass: String,
        message: String,
        stacktrace: String,
        activityName: String,
        isLowRam: Boolean,
        occurredAtMs: Long = System.currentTimeMillis()
    ) {
        if (!enabled) return
        val payload = JSONObject().apply {
            put("kind", kind.lowercase().take(16))
            put("exceptionClass", exceptionClass.take(180))
            put("message", message.take(500))
            put("stacktrace", stacktrace.take(16 * 1024))
            put("activityName", activityName.take(120))
            put("androidApi", Build.VERSION.SDK_INT)
            put("isLowRam", isLowRam)
        }
        recordEvent("crash_report", payload, occurredAtMs = occurredAtMs)
    }

    private val sqliteErrorLastReportMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val SQLITE_ERROR_THROTTLE_MS = 60_000L

    fun recordPlaybackSession(payload: JSONObject, occurredAtMs: Long = System.currentTimeMillis()) {
        if (!enabled) return
        recordEvent("playback_session", payload, occurredAtMs = occurredAtMs)
    }

    /**
     * Reports SQLite write/read/migration failures with per-(db, operation) 60s throttling
     * so a full-disk TV never floods telemetry.
     */
    fun recordSqliteErrorThrottled(
        dbName: String,
        operation: String,
        error: Throwable,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!enabled) return
        val key = "$dbName:$operation"
        val prev = sqliteErrorLastReportMs[key] ?: 0L
        if (nowMs - prev < SQLITE_ERROR_THROTTLE_MS) return
        sqliteErrorLastReportMs[key] = nowMs
        val payload = JSONObject().apply {
            put("db", dbName.take(40))
            put("operation", operation.take(64))
            put("errorClass", error.javaClass.simpleName.take(80))
            put("message", (error.message ?: "").take(240))
        }
        recordEvent("sqlite_error", payload, occurredAtMs = nowMs)
    }

    fun recordMemoryTrimSummary(lowMemoryCount: Int, trimBackgroundCount: Int, trimUiHiddenCount: Int) {
        if (!enabled) return
        if (lowMemoryCount <= 0 && trimBackgroundCount <= 0 && trimUiHiddenCount <= 0) return
        val payload = JSONObject().apply {
            put("lowMemoryCount", lowMemoryCount)
            put("trimBackgroundCount", trimBackgroundCount)
            put("trimUiHiddenCount", trimUiHiddenCount)
        }
        recordEvent("memory_trim", payload)
    }

    fun flushAsync(force: Boolean = false) {
        if (!enabled) return
        scope.launch {
            flushInternal(force = force)
        }
    }

    /**
     * Pure backoff calculation for HTTP 429 responses (unit-testable on JVM).
     */
    internal fun computeRateLimitBackoffMs(
        retryAfterSec: Int?,
        consecutiveCount: Int
    ): Long {
        if (retryAfterSec != null && retryAfterSec > 0) {
            return (retryAfterSec.toLong() * 1000L).coerceIn(5_000L, MAX_BACKOFF_MS)
        }
        val shift = (consecutiveCount - 1).coerceIn(0, 5)
        return (BASE_BACKOFF_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
    }

    private suspend fun flushInternal(force: Boolean) {
        if (!enabled || isFlushing) return
        val ctx = appContext ?: return
        val store = bufferStore ?: return

        val now = System.currentTimeMillis()
        if (now < nextAllowedFlushAtMs) return
        if (!force && lastFlushAttemptMs > 0L && (now - lastFlushAttemptMs) < MIN_FLUSH_GAP_MS) return

        val batch = store.peekBatch(TelemetryBufferStore.MAX_BATCH_SEND_SIZE)
        val capsToSend = pendingHardwareCaps
        if (batch.isEmpty() && capsToSend == null) return

        val acctStore = AccountSessionStore(ctx)
        if (!acctStore.hasCredentials()) return

        isFlushing = true
        lastFlushAttemptMs = now
        try {
            val (appVersion, versionCode) = readAppVersionInfo(ctx)
            val result = WiHubAccountClient.sendTelemetryBatch(
                baseUrl = acctStore.getApiBaseUrl(),
                deviceToken = acctStore.deviceToken,
                appVersion = appVersion,
                versionCode = versionCode,
                deviceName = acctStore.getFriendlyDeviceName(),
                hardwareCaps = capsToSend,
                events = batch
            )
            handleFlushResult(ctx, store, batch.size, result, now)
        } catch (t: Throwable) {
            runCatching { Log.w(TAG, "Flush error: ${t.message}") }
        } finally {
            isFlushing = false
        }
    }

    private fun handleFlushResult(
        ctx: Context,
        store: TelemetryBufferStore,
        sentCount: Int,
        result: TelemetryBatchResult,
        nowMs: Long
    ) {
        when {
            result.revoked -> {
                BillingManager.signOut(ctx)
            }
            result.rateLimited -> {
                consecutiveRateLimits = (consecutiveRateLimits + 1).coerceAtMost(8)
                val backoffMs = computeRateLimitBackoffMs(result.retryAfterSec, consecutiveRateLimits)
                nextAllowedFlushAtMs = nowMs + backoffMs
                runCatching { Log.w(TAG, "Telemetry 429 rate-limited; backing off ${backoffMs / 1000}s") }
            }
            result.ok -> {
                consecutiveRateLimits = 0
                nextAllowedFlushAtMs = 0L
                if (sentCount > 0) store.dropFirst(sentCount)
                pendingHardwareCaps = null
            }
            else -> {
                // Transient network or 5xx error: keep queue intact and wait at least 60s
                nextAllowedFlushAtMs = nowMs + BASE_BACKOFF_MS
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readAppVersionInfo(ctx: Context): Pair<String, Int> {
        return runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val vName = pi.versionName.orEmpty()
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.longVersionCode.toInt()
            } else {
                pi.versionCode
            }
            vName to vCode
        }.getOrDefault("" to 0)
    }
}
