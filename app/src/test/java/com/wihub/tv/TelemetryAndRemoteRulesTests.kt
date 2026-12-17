package com.wihub.tv

import com.wihub.tv.billing.RemoteAccountConfig
import com.wihub.tv.billing.WiHubAccountClient
import com.wihub.tv.catalog.MissingSourceReason
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.TheatricalStatus
import com.wihub.tv.data.CloudSyncManager
import com.wihub.tv.data.RemoteRules
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.telemetry.TelemetryBufferStore
import com.wihub.tv.telemetry.TelemetryReporter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TelemetryAndRemoteRulesTests {

    @Test
    fun sanitizeHostCollapsesPrivateAndCustomUserSourcesToCustomHost() {
        // Default public add-on URLs keep only their safe public domain
        assertFalse(TelemetryReporter.isCustomAddonUrl(WiHubConfig.FENIXFLIX_MANIFEST_URL))
        assertEquals(
            "fenixflix.fenixhub.online",
            TelemetryReporter.sanitizeHost(
                "https://user:secret@fenixflix.fenixhub.online:8443/stream/movie/tt123.json?token=xyz"
            )
        )

        // Private user-added add-on or IPTV playlist MUST collapse strictly to "custom_host"
        val privateAddon = "https://meu-addon-privado.example.org/token-abc/manifest.json"
        val privateIptv = "https://painel-privado.iptv.net/get.php?username=joao&password=123"
        assertTrue(TelemetryReporter.isCustomAddonUrl(privateAddon))
        assertTrue(TelemetryReporter.isCustomPlaylistUrl(privateIptv))
        assertEquals(
            "custom_host",
            TelemetryReporter.sanitizeHost(privateAddon, isUserCustom = TelemetryReporter.isCustomAddonUrl(privateAddon))
        )
        assertEquals(
            "custom_host",
            TelemetryReporter.sanitizeHost(privateIptv, isUserCustom = TelemetryReporter.isCustomPlaylistUrl(privateIptv))
        )

        // Default WiHub IPTV playlist is recognized as non-custom
        assertFalse(TelemetryReporter.isCustomPlaylistUrl(WiHubConfig.DEFAULT_PLAYLISTS.first().m3uUrl))

        // Local/LAN hosts always collapse to "custom_host" even without isUserCustom
        assertEquals("custom_host", TelemetryReporter.sanitizeHost("http://192.168.1.50:8080/live/1.ts"))
        assertEquals("custom_host", TelemetryReporter.sanitizeHost("http://10.0.0.12/stream.m3u8"))
        assertEquals("custom_host", TelemetryReporter.sanitizeHost("http://localhost:8000/test"))
    }

    @Test
    fun circularTelemetryBufferEnforcesBoundsAndWipesBothFilesOnOptOut() {
        val tempDir = Files.createTempDirectory("wihub-telemetry-test").toFile()
        try {
            val store = TelemetryBufferStore(tempDir, maxEvents = 10, maxBytes = 8 * 1024)

            // Append 15 events -> FIFO drops oldest 5 and keeps latest 10
            for (i in 1..15) {
                val ev = JSONObject().put("eventType", "source_health").put("seq", i)
                assertTrue(store.append(ev))
            }
            assertEquals(10, store.count())
            val batch = store.peekBatch(5)
            assertEquals(5, batch.size)
            assertEquals(6, batch.first().getInt("seq"))
            assertEquals(10, batch.last().getInt("seq"))

            store.dropFirst(5)
            assertEquals(5, store.count())
            assertEquals(11, store.peekBatch(5).first().getInt("seq"))

            // Simulate pending_crash.json on disk alongside wihub_telemetry.jsonl
            store.pendingCrashFile.writeText("""{"kind":"crash","exceptionClass":"Test"}""", Charsets.UTF_8)
            assertTrue(store.telemetryFile.exists())
            assertTrue(store.pendingCrashFile.exists())

            // Opt-out wipe deletes BOTH files immediately
            store.wipeAll()
            assertFalse(store.telemetryFile.exists())
            assertFalse(store.pendingCrashFile.exists())
            assertEquals(0, store.count())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun rateLimitBackoffRespectsRetryAfterAndExponentialFallback() {
        // Explicit Retry-After header takes precedence
        assertEquals(90_000L, TelemetryReporter.computeRateLimitBackoffMs(retryAfterSec = 90, consecutiveCount = 1))
        // Clamped to min 5s and max 15min
        assertEquals(5_000L, TelemetryReporter.computeRateLimitBackoffMs(retryAfterSec = 1, consecutiveCount = 1))
        assertEquals(900_000L, TelemetryReporter.computeRateLimitBackoffMs(retryAfterSec = 3600, consecutiveCount = 1))

        // Exponential backoff when Retry-After is absent: 60s -> 120s -> 240s -> 480s -> capped 900s
        assertEquals(60_000L, TelemetryReporter.computeRateLimitBackoffMs(null, consecutiveCount = 1))
        assertEquals(120_000L, TelemetryReporter.computeRateLimitBackoffMs(null, consecutiveCount = 2))
        assertEquals(240_000L, TelemetryReporter.computeRateLimitBackoffMs(null, consecutiveCount = 3))
        assertEquals(480_000L, TelemetryReporter.computeRateLimitBackoffMs(null, consecutiveCount = 4))
        assertEquals(900_000L, TelemetryReporter.computeRateLimitBackoffMs(null, consecutiveCount = 5))
    }

    @Test
    fun remoteRulesAndDiagnosticsPreferencePersistToDiskAndSurviveCloudMerge() {
        val tempDir = Files.createTempDirectory("wihub-config-test").toFile()
        try {
            val rules = RemoteRules(
                version = 4,
                demotedStreamHosts = listOf("badger", "slow-cdn.example.net"),
                blockedStreamHosts = listOf("dead-mirror.example.com"),
                deadIptvHosts = listOf("otteravision.com", "dead-tv.example.org"),
                updatedAt = "2026-12-16T21:00:00Z"
            )
            val original = WiHubConfig(
                diagnosticsEnabled = false,
                remoteRules = rules
            )

            // Persist to disk file (exact same JSON serialization used by WiHubConfigStore)
            val cfgFile = File(tempDir, "wihub_config.json")
            cfgFile.writeText(original.toJson().toString(2), Charsets.UTF_8)

            val restored = WiHubConfig.fromJson(cfgFile.readText(Charsets.UTF_8))
            assertFalse(restored.diagnosticsEnabled)
            assertEquals(4, restored.remoteRules.version)
            assertEquals(listOf("badger", "slow-cdn.example.net"), restored.remoteRules.demotedStreamHosts)
            assertEquals(listOf("dead-mirror.example.com"), restored.remoteRules.blockedStreamHosts)
            assertEquals(listOf("otteravision.com", "dead-tv.example.org"), restored.remoteRules.deadIptvHosts)

            // Parse /api/tv/config response including remoteRules and merge into local config
            val serverPayload = """
                {
                  "config": { "showWeather": true, "weatherCity": "Curitiba", "weatherAuto": false },
                  "remoteRules": {
                    "version": 5,
                    "demotedStreamHosts": ["cdn-lento.net"],
                    "blockedStreamHosts": ["quebrado.io"],
                    "deadIptvHosts": ["otteravision.com", "morto.tv"],
                    "updatedAt": "2026-12-16T22:00:00Z"
                  }
                }
            """.trimIndent()
            val parsedResp = WiHubAccountClient.parseRemoteConfigResponse(serverPayload)
            assertNotNull(parsedResp)
            assertNotNull(parsedResp?.remoteRules)
            assertEquals(5, parsedResp!!.remoteRules!!.version)

            val merged = CloudSyncManager.mergeCloudConfigIntoLocal(
                local = restored,
                remote = parsedResp.config ?: RemoteAccountConfig(),
                deviceWall = null,
                hasLocalCustomFile = false,
                remoteRules = parsedResp.remoteRules
            )
            assertTrue(merged.changed)
            // Device-local opt-out MUST never be overwritten by cloud sync
            assertFalse(merged.config.diagnosticsEnabled)
            // New remoteRules MUST be merged & ready to persist on disk
            assertEquals(5, merged.config.remoteRules.version)
            assertEquals(listOf("cdn-lento.net"), merged.config.remoteRules.demotedStreamHosts)
            assertEquals(listOf("quebrado.io"), merged.config.remoteRules.blockedStreamHosts)
            assertEquals(listOf("otteravision.com", "morto.tv"), merged.config.remoteRules.deadIptvHosts)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mirrorKeyExtractsRealHostAndPrioritizeAppliesDemotedAndBlockedRemoteRules() {
        val streamKnown = ResolvedStream(
            addonName = "FenixFlix",
            title = "1080p Dublado · Crown",
            directHttpUrl = "https://node1.crown-cdn.com/video.mp4",
            infoHash = null
        )
        val streamUnknownHost = ResolvedStream(
            addonName = "FenixFlix",
            title = "1080p Dublado · Servidor X",
            directHttpUrl = "https://edge2.novohost.net/stream.m3u8",
            infoHash = null
        )
        val streamBlocked = ResolvedStream(
            addonName = "FenixFlix",
            title = "1080p Dublado · Quebrado",
            directHttpUrl = "https://sub.broken-mirror.org/file.mp4",
            infoHash = null
        )
        val streamHealthy = ResolvedStream(
            addonName = "FenixFlix",
            title = "1080p Dublado · Estavel",
            directHttpUrl = "https://fast.good-cdn.org/file.mp4",
            infoHash = null
        )

        // Known label returns known key; unknown label falls back to real normalized hostname
        assertEquals("crown", ResolvedStream.extractServerKey(streamKnown.title, streamKnown.directHttpUrl))
        assertEquals("edge2.novohost.net", ResolvedStream.extractServerKey(streamUnknownHost.title, streamUnknownHost.directHttpUrl))

        val prioritized = ResolvedStream.prioritizeStreams(
            streams = listOf(streamBlocked, streamUnknownHost, streamKnown, streamHealthy),
            demotedStreamHosts = setOf("novohost.net", "crown"),
            blockedStreamHosts = setOf("broken-mirror.org")
        )

        // Blocked host (including subdomain match) is filtered out
        assertEquals(3, prioritized.size)
        assertFalse(prioritized.any { it.directHttpUrl == streamBlocked.directHttpUrl })
        // Healthy host comes first; demoted hosts ("novohost.net" subdomain & "crown") move to the end
        assertEquals(streamHealthy.directHttpUrl, prioritized.first().directHttpUrl)
    }

    @Test
    fun missingSourceClassifierDistinguishesAllSixRootCauses() {
        val cleanHttp = ResolvedStream("Fenix", "1080p Dublado", "https://cdn.ok.com/a.mp4", null)
        val camHttp = ResolvedStream("Fenix", "HDTS CAM Dublado", "https://cdn.ok.com/cam.mp4", null)

        // Playable clean HTTP -> null (no missing source)
        assertNull(
            MissingSourceReason.classify(
                playableHttpStreams = listOf(cleanHttp),
                torrentOnlyCount = 0,
                hadTimeout = false,
                theatricalStatus = TheatricalStatus.NONE
            )
        )

        // 1. no_digital_yet
        assertEquals(
            MissingSourceReason.NO_DIGITAL_YET,
            MissingSourceReason.classify(emptyList(), 0, false, TheatricalStatus.NO_DIGITAL_YET)
        )

        // 2. cam_only
        assertEquals(
            MissingSourceReason.CAM_ONLY,
            MissingSourceReason.classify(listOf(camHttp), 0, false, TheatricalStatus.CAM_ONLY)
        )

        // 3. torrent_only (infoHash streams discarded silently)
        assertEquals(
            MissingSourceReason.TORRENT_ONLY,
            MissingSourceReason.classify(emptyList(), torrentOnlyCount = 4, hadTimeout = false, TheatricalStatus.NONE)
        )

        // 4. addon_timeout
        assertEquals(
            MissingSourceReason.ADDON_TIMEOUT,
            MissingSourceReason.classify(emptyList(), torrentOnlyCount = 0, hadTimeout = true, TheatricalStatus.NONE)
        )

        // 5. zero_sources
        assertEquals(
            MissingSourceReason.ZERO_SOURCES,
            MissingSourceReason.classify(emptyList(), torrentOnlyCount = 0, hadTimeout = false, TheatricalStatus.NONE)
        )

        // 6. all_sources_failed
        assertEquals(
            MissingSourceReason.ALL_SOURCES_FAILED,
            MissingSourceReason.classify(listOf(cleanHttp), 0, false, TheatricalStatus.NONE, allSourcesFailedInPlayer = true)
        )
    }
}
