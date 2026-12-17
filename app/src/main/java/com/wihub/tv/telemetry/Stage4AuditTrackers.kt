package com.wihub.tv.telemetry

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure, JVM-testable per-key time throttle guard used to prevent offline/error loops
 * from flooding the 200-event / 128 KB circular telemetry buffer on 1 GB RAM TVs.
 */
class EventThrottleGuard(private val minIntervalMs: Long) {
    private val lastEmittedMs = ConcurrentHashMap<String, Long>()

    fun tryAcquire(key: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = key.trim().lowercase()
        val prev = lastEmittedMs[clean]
        if (prev != null && nowMs - prev < minIntervalMs) {
            return false
        }
        lastEmittedMs[clean] = nowMs
        return true
    }

    fun reset() {
        lastEmittedMs.clear()
    }
}

/**
 * Pure, JVM-testable Cold Start tracker for MainActivity's 5 splash readiness flags.
 *
 * Contract aligned strictly with `web/lib/adminMetrics.ts` (`getAdminStabilityMetrics`):
 * - `totalMs`, `hitSafetyCap`, `wallpaperMs`, `appsMs`, `continueMs`, `weatherMs`, `catalogMs`
 * - `isDefaultHomeLauncher`, `lanConsolesCount`
 *
 * Guarantees at most ONE `cold_start` event per process lifecycle (never re-emits when returning
 * from another Activity or recreating MainActivity).
 */
class ColdStartTracker(
    private val emitter: (JSONObject) -> Unit = { payload ->
        TelemetryReporter.recordEvent("cold_start", payload)
    }
) {
    private val processEmitted = AtomicBoolean(false)

    @Volatile
    private var startElapsedMs: Long = -1L

    @Volatile
    private var wallpaperMs: Int? = null

    @Volatile
    private var appsMs: Int? = null

    @Volatile
    private var continueMs: Int? = null

    @Volatile
    private var weatherMs: Int? = null

    @Volatile
    private var catalogMs: Int? = null

    fun markProcessStart(elapsedRealtimeMs: Long) {
        if (processEmitted.get()) return
        if (startElapsedMs < 0L) {
            startElapsedMs = elapsedRealtimeMs
        }
    }

    fun markWallpaperReady(elapsedRealtimeMs: Long) {
        if (wallpaperMs == null) wallpaperMs = elapsedSinceStart(elapsedRealtimeMs)
    }

    fun markAppsReady(elapsedRealtimeMs: Long) {
        if (appsMs == null) appsMs = elapsedSinceStart(elapsedRealtimeMs)
    }

    fun markContinueReady(elapsedRealtimeMs: Long) {
        if (continueMs == null) continueMs = elapsedSinceStart(elapsedRealtimeMs)
    }

    fun markWeatherReady(elapsedRealtimeMs: Long) {
        if (weatherMs == null) weatherMs = elapsedSinceStart(elapsedRealtimeMs)
    }

    fun markCatalogReady(elapsedRealtimeMs: Long) {
        if (catalogMs == null) catalogMs = elapsedSinceStart(elapsedRealtimeMs)
    }

    fun hasEmitted(): Boolean = processEmitted.get()

    /**
     * Completes cold-start measurement and emits strictly ONCE per process.
     * Returns the emitted payload JSON, or `null` if already emitted.
     */
    fun completeOnce(
        elapsedRealtimeMs: Long,
        hitSafetyCap: Boolean,
        isDefaultHomeLauncher: Boolean,
        lanConsolesCount: Int
    ): JSONObject? {
        if (!processEmitted.compareAndSet(false, true)) return null
        val total = elapsedSinceStart(elapsedRealtimeMs) ?: 0
        val payload = JSONObject().apply {
            put("totalMs", total)
            put("hitSafetyCap", hitSafetyCap)
            wallpaperMs?.let { put("wallpaperMs", it) }
            appsMs?.let { put("appsMs", it) }
            continueMs?.let { put("continueMs", it) }
            weatherMs?.let { put("weatherMs", it) }
            catalogMs?.let { put("catalogMs", it) }
            put("isDefaultHomeLauncher", isDefaultHomeLauncher)
            put("lanConsolesCount", lanConsolesCount.coerceAtLeast(0))
        }
        emitter(payload)
        return payload
    }

    internal fun resetForTest() {
        processEmitted.set(false)
        startElapsedMs = -1L
        wallpaperMs = null
        appsMs = null
        continueMs = null
        weatherMs = null
        catalogMs = null
    }

    private fun elapsedSinceStart(nowElapsedMs: Long): Int? {
        val start = startElapsedMs
        if (start < 0L) return null
        return (nowElapsedMs - start).coerceIn(0L, 120_000L).toInt()
    }

    companion object {
        val processInstance = ColdStartTracker()
    }
}

/**
 * Pure, JVM-testable Search session audit tracker.
 *
 * Anti-flood guarantee:
 * - Never emits on every keystroke during typing/debounce.
 * - Holds only the latest completed search state and emits ONCE when:
 *   (a) the user clicks a result (`recordClick`),
 *   (b) a new distinct search finishes (`onSearchCompleted` flushes the previous pending one as abandoned), or
 *   (c) the user leaves SearchActivity (`flushPendingAsAbandoned`).
 * - ASR voice errors without a transcribed query emit a single `search_audit` event with `asrError` set.
 *
 * Contract aligned strictly with `web/app/api/tv/telemetry/route.ts` and `web/lib/adminMetrics.ts`:
 * `queryNormalized`, `inputMode`, `resultsCount`, `verifiedCount`, `latencyMs`, `clickedKind`, `abandoned`, `asrError`.
 */
class SearchSessionAuditTracker(
    private val emitter: (JSONObject) -> Unit = { payload ->
        TelemetryReporter.recordEvent("search_audit", payload)
    }
) {
    private data class PendingSearch(
        val queryNormalized: String,
        val inputMode: String,
        val resultsCount: Int,
        val verifiedCount: Int,
        val latencyMs: Int
    )

    private var pending: PendingSearch? = null

    fun normalizeQuery(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").lowercase().take(120)

    fun normalizeInputMode(raw: String): String = when (raw.trim().lowercase()) {
        MODE_VOICE_SYSTEM -> MODE_VOICE_SYSTEM
        MODE_VOICE_INLINE -> MODE_VOICE_INLINE
        else -> MODE_TEXT
    }

    /**
     * Records a completed search execution (after debounce & network/local queries finish).
     * If a previous unclicked query was still pending (and is not a prefix of the refined query),
     * flushes the previous query as abandoned first.
     */
    fun onSearchCompleted(
        rawQuery: String,
        inputMode: String,
        resultsCount: Int,
        verifiedCount: Int,
        latencyMs: Int
    ) {
        val normalized = normalizeQuery(rawQuery)
        if (normalized.length < 2) return
        val mode = normalizeInputMode(inputMode)
        val prev = pending
        if (prev != null && prev.queryNormalized != normalized) {
            // If user is simply continuing to type the same word/phrase (e.g. "bat" -> "batman"),
            // replace pending silently without emitting an abandoned intermediate prefix!
            val isRefinement = normalized.startsWith(prev.queryNormalized) ||
                prev.queryNormalized.startsWith(normalized)
            if (!isRefinement) {
                emit(prev, clickedKind = null, abandoned = true, asrError = null)
            }
        }
        pending = PendingSearch(
            queryNormalized = normalized,
            inputMode = mode,
            resultsCount = resultsCount.coerceAtLeast(0),
            verifiedCount = verifiedCount.coerceAtLeast(0),
            latencyMs = latencyMs.coerceIn(0, 60_000)
        )
    }

    /**
     * Marks the active search as converted (user clicked a movie, series, live channel, app, or trailer)
     * and emits immediately once, clearing the pending search so leaving the screen won't duplicate it.
     */
    fun onResultClicked(clickedKind: String): JSONObject? {
        val cur = pending ?: return null
        pending = null
        return emit(
            cur,
            clickedKind = clickedKind.trim().lowercase().take(32).ifEmpty { "other" },
            abandoned = false,
            asrError = null
        )
    }

    /**
     * Flushes any pending unclicked search as `abandoned = true` (called on `onStop` / clear).
     */
    fun flushPendingAsAbandoned(): JSONObject? {
        val cur = pending ?: return null
        pending = null
        return emit(cur, clickedKind = null, abandoned = true, asrError = null)
    }

    /**
     * Emits a voice recognition failure without polluting search query text.
     */
    fun recordAsrError(inputMode: String, errorCode: String): JSONObject {
        val mode = normalizeInputMode(inputMode)
        val cleanErr = errorCode.trim().lowercase().take(64).ifEmpty { "unknown" }
        val payload = JSONObject().apply {
            put("queryNormalized", "")
            put("inputMode", mode)
            put("resultsCount", 0)
            put("verifiedCount", 0)
            put("abandoned", true)
            put("asrError", cleanErr)
        }
        emitter(payload)
        return payload
    }

    fun hasPending(): Boolean = pending != null

    private fun emit(
        search: PendingSearch,
        clickedKind: String?,
        abandoned: Boolean,
        asrError: String?
    ): JSONObject {
        val payload = JSONObject().apply {
            put("queryNormalized", search.queryNormalized)
            put("inputMode", search.inputMode)
            put("resultsCount", search.resultsCount)
            put("verifiedCount", search.verifiedCount)
            put("latencyMs", search.latencyMs)
            if (clickedKind != null) put("clickedKind", clickedKind)
            put("abandoned", abandoned)
            if (asrError != null) put("asrError", asrError)
        }
        emitter(payload)
        return payload
    }

    companion object {
        const val MODE_TEXT = "text"
        const val MODE_VOICE_SYSTEM = "voice_system"
        const val MODE_VOICE_INLINE = "voice_inline"
    }
}

/**
 * Pure, JVM-testable aggregator for poster/artwork load failures.
 *
 * Anti-flood guarantee:
 * - Never emits 1 event per broken poster!
 * - Buckets failures by sanitized CDN hostname (private/custom hosts collapse to `"custom_host"`).
 * - Flushes 1 consolidated `poster_failures_summary` event only when accumulated failures reach
 *   [flushThreshold] or when explicitly flushed (e.g., on memory trim / background pause).
 */
class PosterFailureAggregator(
    private val flushThreshold: Int = DEFAULT_FLUSH_THRESHOLD,
    private val minFlushIntervalMs: Long = DEFAULT_MIN_FLUSH_INTERVAL_MS,
    private val emitter: (JSONObject) -> Unit = { payload ->
        TelemetryReporter.recordEvent("poster_failures_summary", payload)
    }
) {
    private val lock = Any()
    private val countsByHost = LinkedHashMap<String, Int>()
    private var totalFailed: Int = 0
    private var lastFlushMs: Long = 0L

    fun recordFailure(rawUrl: String, nowMs: Long = System.currentTimeMillis()): JSONObject? {
        val host = TelemetryReporter.sanitizeHost(rawUrl).ifBlank { "unknown" }
        var snapshotToEmit: JSONObject? = null
        synchronized(lock) {
            if (countsByHost.size < MAX_TRACKED_HOSTS || countsByHost.containsKey(host)) {
                countsByHost[host] = (countsByHost[host] ?: 0) + 1
            } else {
                countsByHost["other"] = (countsByHost["other"] ?: 0) + 1
            }
            totalFailed += 1
            val canEmitByTime = lastFlushMs == 0L || (nowMs - lastFlushMs) >= minFlushIntervalMs
            if (totalFailed >= flushThreshold && canEmitByTime) {
                snapshotToEmit = buildAndResetLocked(nowMs)
            }
        }
        snapshotToEmit?.let { emitter(it) }
        return snapshotToEmit
    }

    fun flushIfPending(nowMs: Long = System.currentTimeMillis()): JSONObject? {
        val snapshotToEmit = synchronized(lock) {
            if (totalFailed <= 0) return null
            buildAndResetLocked(nowMs)
        }
        emitter(snapshotToEmit)
        return snapshotToEmit
    }

    fun pendingTotal(): Int = synchronized(lock) { totalFailed }

    fun resetForTest() {
        synchronized(lock) {
            countsByHost.clear()
            totalFailed = 0
            lastFlushMs = 0L
        }
    }

    private fun buildAndResetLocked(nowMs: Long): JSONObject {
        val hostsJson = JSONObject()
        countsByHost.forEach { (host, cnt) -> hostsJson.put(host, cnt) }
        val payload = JSONObject().apply {
            put("hosts", hostsJson)
            put("totalFailed", totalFailed)
        }
        countsByHost.clear()
        totalFailed = 0
        lastFlushMs = nowMs
        return payload
    }

    companion object {
        const val DEFAULT_FLUSH_THRESHOLD = 10
        const val DEFAULT_MIN_FLUSH_INTERVAL_MS = 60_000L
        private const val MAX_TRACKED_HOSTS = 20

        val shared = PosterFailureAggregator()
    }
}
