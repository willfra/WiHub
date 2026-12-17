package com.wihub.tv

import com.wihub.tv.billing.LicenseVerifier
import com.wihub.tv.telemetry.ColdStartTracker
import com.wihub.tv.telemetry.EventThrottleGuard
import com.wihub.tv.telemetry.PosterFailureAggregator
import com.wihub.tv.telemetry.SearchSessionAuditTracker
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage4AuditAndFunnelTests {

    @Test
    fun coldStartTrackerMeasuresAllFiveFlagsAndEmitsStrictlyOncePerProcess() {
        val emitted = mutableListOf<JSONObject>()
        val tracker = ColdStartTracker { emitted.add(it) }

        tracker.markProcessStart(10_000L)
        tracker.markWallpaperReady(10_180L)
        tracker.markAppsReady(10_420L)
        tracker.markContinueReady(10_650L)
        tracker.markWeatherReady(11_100L)
        tracker.markCatalogReady(11_350L)

        // Second mark on same flag must not overwrite initial readiness timing
        tracker.markWallpaperReady(15_000L)

        val first = tracker.completeOnce(
            elapsedRealtimeMs = 11_900L,
            hitSafetyCap = false,
            isDefaultHomeLauncher = true,
            lanConsolesCount = 2
        )
        assertNotNull(first)
        assertEquals(1, emitted.size)
        assertEquals(1_900, first!!.getInt("totalMs"))
        assertFalse(first.getBoolean("hitSafetyCap"))
        assertEquals(180, first.getInt("wallpaperMs"))
        assertEquals(420, first.getInt("appsMs"))
        assertEquals(650, first.getInt("continueMs"))
        assertEquals(1_100, first.getInt("weatherMs"))
        assertEquals(1_350, first.getInt("catalogMs"))
        assertTrue(first.getBoolean("isDefaultHomeLauncher"))
        assertEquals(2, first.getInt("lanConsolesCount"))

        // Returning to MainActivity or recreating Activity must NEVER emit a second cold_start
        val duplicate = tracker.completeOnce(
            elapsedRealtimeMs = 45_000L,
            hitSafetyCap = true,
            isDefaultHomeLauncher = true,
            lanConsolesCount = 2
        )
        assertNull(duplicate)
        assertEquals(1, emitted.size)
    }

    @Test
    fun coldStartTrackerReportsSafetyCapWhen6sTimeoutTriggers() {
        val emitted = mutableListOf<JSONObject>()
        val tracker = ColdStartTracker { emitted.add(it) }

        tracker.markProcessStart(1_000L)
        tracker.markWallpaperReady(1_200L)
        tracker.markAppsReady(1_500L)
        // Weather & Catalog never completed before 6s safety cap

        val payload = tracker.completeOnce(
            elapsedRealtimeMs = 7_050L,
            hitSafetyCap = true,
            isDefaultHomeLauncher = false,
            lanConsolesCount = 0
        )
        assertNotNull(payload)
        assertEquals(6_050, payload!!.getInt("totalMs"))
        assertTrue(payload.getBoolean("hitSafetyCap"))
        assertEquals(200, payload.getInt("wallpaperMs"))
        assertEquals(500, payload.getInt("appsMs"))
        assertFalse(payload.has("weatherMs"))
        assertFalse(payload.has("catalogMs"))
    }

    @Test
    fun searchAuditAvoidsKeystrokeFloodAndEmitsSingleConversionOrAbandonment() {
        val emitted = mutableListOf<JSONObject>()
        val tracker = SearchSessionAuditTracker { emitted.add(it) }

        // User progressively refines typing ("bat" -> "batman"): must NOT emit intermediate prefix!
        tracker.onSearchCompleted("Bat", "text", resultsCount = 12, verifiedCount = 10, latencyMs = 310)
        tracker.onSearchCompleted("  Batman  ", "text", resultsCount = 6, verifiedCount = 5, latencyMs = 280)
        assertEquals(0, emitted.size)

        // User clicks a movie result -> emits once with clickedKind="movie", abandoned=false
        val clicked = tracker.onResultClicked("movie")
        assertNotNull(clicked)
        assertEquals(1, emitted.size)
        assertEquals("batman", clicked!!.getString("queryNormalized"))
        assertEquals("text", clicked.getString("inputMode"))
        assertEquals(6, clicked.getInt("resultsCount"))
        assertEquals(5, clicked.getInt("verifiedCount"))
        assertEquals(280, clicked.getInt("latencyMs"))
        assertEquals("movie", clicked.getString("clickedKind"))
        assertFalse(clicked.getBoolean("abandoned"))

        // Leaving SearchActivity after clicking must NOT duplicate the event
        assertNull(tracker.flushPendingAsAbandoned())
        assertEquals(1, emitted.size)

        // New voice zero-result search that user abandons when leaving the screen
        tracker.onSearchCompleted("filme inexistente xyz", "voice_system", resultsCount = 0, verifiedCount = 0, latencyMs = 450)
        assertEquals(1, emitted.size)
        val abandoned = tracker.flushPendingAsAbandoned()
        assertNotNull(abandoned)
        assertEquals(2, emitted.size)
        assertEquals("filme inexistente xyz", abandoned!!.getString("queryNormalized"))
        assertEquals("voice_system", abandoned.getString("inputMode"))
        assertEquals(0, abandoned.getInt("resultsCount"))
        assertTrue(abandoned.getBoolean("abandoned"))
        assertFalse(abandoned.has("clickedKind"))
    }

    @Test
    fun searchAuditFlushesPreviousUnrelatedQueryAndRecordsVoiceAsrErrors() {
        val emitted = mutableListOf<JSONObject>()
        val tracker = SearchSessionAuditTracker { emitted.add(it) }

        tracker.onSearchCompleted("matrix", "text", resultsCount = 4, verifiedCount = 4, latencyMs = 200)
        // Switching to a completely different query flushes "matrix" as abandoned
        tracker.onSearchCompleted("interstellar", "voice_inline", resultsCount = 3, verifiedCount = 3, latencyMs = 250)
        assertEquals(1, emitted.size)
        assertEquals("matrix", emitted[0].getString("queryNormalized"))
        assertTrue(emitted[0].getBoolean("abandoned"))

        // Voice ASR error emits cleanly without polluting queryNormalized
        val asr = tracker.recordAsrError("voice_inline", "no_match")
        assertEquals(2, emitted.size)
        assertEquals("", asr.getString("queryNormalized"))
        assertEquals("voice_inline", asr.getString("inputMode"))
        assertEquals("no_match", asr.getString("asrError"))
        assertTrue(asr.getBoolean("abandoned"))
    }

    @Test
    fun licenseVerifierDetectsClockRollbackBeyondNtpTolerance() {
        val serverTime = 1_750_000_000_000L
        val issuedAt = serverTime - 60_000L

        // Normal clock (ahead of server time) -> no rollback
        assertNull(
            LicenseVerifier.detectClockRollback(
                nowMs = serverTime + 10_000L,
                lastVerifiedServerTimeMs = serverTime,
                issuedAtMs = issuedAt
            )
        )

        // Small 2-minute NTP drift -> ignored (within 5-minute tolerance)
        assertNull(
            LicenseVerifier.detectClockRollback(
                nowMs = serverTime - 2 * 60_000L,
                lastVerifiedServerTimeMs = serverTime,
                issuedAtMs = issuedAt
            )
        )

        // Significant 3-hour clock rollback -> detected against server_time
        val detectedServer = LicenseVerifier.detectClockRollback(
            nowMs = serverTime - 3 * 3_600_000L,
            lastVerifiedServerTimeMs = serverTime,
            issuedAtMs = issuedAt
        )
        assertNotNull(detectedServer)
        assertEquals(3 * 3_600_000L, detectedServer!!.rollbackDeltaMs)
        assertEquals(180, detectedServer.rollbackMinutes)
        assertEquals("server_time", detectedServer.referenceSource)

        // Rollback detected against issuedAtMs when lastVerifiedServerTimeMs is lower/zero
        val detectedIssued = LicenseVerifier.detectClockRollback(
            nowMs = issuedAt - 20 * 60_000L,
            lastVerifiedServerTimeMs = 0L,
            issuedAtMs = issuedAt
        )
        assertNotNull(detectedIssued)
        assertEquals(20, detectedIssued!!.rollbackMinutes)
        assertEquals("issued_at", detectedIssued.referenceSource)
    }

    @Test
    fun eventThrottleGuardAndPosterAggregatorPreventTelemetryFlood() {
        val guard = EventThrottleGuard(minIntervalMs = 15 * 60_000L)
        assertTrue(guard.tryAcquire("open-meteo.com", nowMs = 1_000_000L))
        assertFalse(guard.tryAcquire("open-meteo.com", nowMs = 1_060_000L))
        // Different key is independent
        assertTrue(guard.tryAcquire("ipwho.is", nowMs = 1_060_000L))
        // After 15 min window, allowed again
        assertTrue(guard.tryAcquire("open-meteo.com", nowMs = 1_000_000L + 15 * 60_000L))

        // Poster failure aggregator batches by sanitized host instead of emitting 1 event per poster
        val summaries = mutableListOf<JSONObject>()
        val aggregator = PosterFailureAggregator(flushThreshold = 4, minFlushIntervalMs = 0L) {
            summaries.add(it)
        }
        assertNull(aggregator.recordFailure("https://image.tmdb.org/t/p/w342/a.jpg", nowMs = 1000L))
        assertNull(aggregator.recordFailure("https://image.tmdb.org/t/p/w342/b.jpg", nowMs = 1100L))
        assertNull(aggregator.recordFailure("http://192.168.1.10/posters/private.jpg", nowMs = 1200L))
        assertEquals(0, summaries.size)

        val flushed = aggregator.recordFailure("https://images.metahub.space/poster/medium/tt1/img", nowMs = 1300L)
        assertNotNull(flushed)
        assertEquals(1, summaries.size)
        assertEquals(4, flushed!!.getInt("totalFailed"))
        val hosts = flushed.getJSONObject("hosts")
        assertEquals(2, hosts.getInt("image.tmdb.org"))
        assertEquals(1, hosts.getInt("custom_host"))
        assertEquals(1, hosts.getInt("images.metahub.space"))
        assertEquals(0, aggregator.pendingTotal())
    }
}
