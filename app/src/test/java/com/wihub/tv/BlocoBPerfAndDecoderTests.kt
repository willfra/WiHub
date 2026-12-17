package com.wihub.tv

import com.wihub.tv.player.CreditsSegmentsClient
import com.wihub.tv.player.PlaybackSessionMetrics
import com.wihub.tv.player.StreamProbeUtils
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class BlocoBPerfAndDecoderTests {

    @Test
    fun creditsSegmentsClientRunsOffCallerThreadParsesJsonAndCachesResult() {
        CreditsSegmentsClient.clearCache()
        val requestCount = AtomicInteger(0)
        val server = ServerSocket(0)
        val port = server.localPort
        val serverThread = thread(start = true, isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                requestCount.incrementAndGet()
                runCatching {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val (status, body) = if (requestLine.contains("tt9999001")) {
                            "200 OK" to """{"credits":[{"start_ms":5421000,"end_ms":5600000}]}"""
                        } else {
                            "404 Not Found" to """{"error":"not_found"}"""
                        }
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val resp = buildString {
                            append("HTTP/1.1 ").append(status).append("\r\n")
                            append("Content-Type: application/json\r\n")
                            append("Content-Length: ").append(bytes.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        s.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        s.getOutputStream().write(bytes)
                        s.getOutputStream().flush()
                    }
                }
            }
        }

        try {
            val baseUrl = "http://127.0.0.1:$port"
            val first = runBlocking {
                CreditsSegmentsClient.fetchCreditsStartMs(
                    mediaType = "movie",
                    contentId = "tt9999001",
                    baseUrl = baseUrl
                )
            }
            assertEquals(5_421_000L, first)
            assertEquals(1, requestCount.get())

            // Second lookup hits in-memory LRU cache without touching network
            val second = runBlocking {
                CreditsSegmentsClient.fetchCreditsStartMs(
                    mediaType = "movie",
                    contentId = "tt9999001",
                    baseUrl = baseUrl
                )
            }
            assertEquals(5_421_000L, second)
            assertEquals(1, requestCount.get())

            // HTTP 404 returns null cleanly and caches negative result
            val missing = runBlocking {
                CreditsSegmentsClient.fetchCreditsStartMs(
                    mediaType = "movie",
                    contentId = "tt9999404",
                    baseUrl = baseUrl
                )
            }
            assertNull(missing)
            assertEquals(2, requestCount.get())
        } finally {
            runCatching { server.close() }
            serverThread.join(1_000L)
            CreditsSegmentsClient.clearCache()
        }
    }

    @Test
    fun streamProbeUtilsTunesLowRamVodBufferPolicyAndProbeContracts() {
        assertEquals("bytes=0-16383", StreamProbeUtils.PROBE_RANGE_HEADER)
        assertEquals(2_500L, StreamProbeUtils.PROBE_TIMEOUT_MS)

        // Low-RAM VOD: fast startup (800ms) + conservative post-rebuffer (3500ms) to preserve 0 rebuffers
        val lowRamVod = StreamProbeUtils.computeBufferPolicy(isTrailer = false, isLowRam = true)
        assertEquals(8_000, lowRamVod.minBufferMs)
        assertEquals(20_000, lowRamVod.maxBufferMs)
        assertEquals(800, lowRamVod.bufferForPlaybackMs)
        assertEquals(3_500, lowRamVod.bufferForPlaybackAfterRebufferMs)
        assertTrue(lowRamVod.bufferForPlaybackAfterRebufferMs >= 3_500)
        assertTrue(lowRamVod.bufferForPlaybackMs < lowRamVod.bufferForPlaybackAfterRebufferMs)

        // Standard-RAM VOD
        val stdVod = StreamProbeUtils.computeBufferPolicy(isTrailer = false, isLowRam = false)
        assertEquals(10_000, stdVod.minBufferMs)
        assertEquals(25_000, stdVod.maxBufferMs)
        assertEquals(1_000, stdVod.bufferForPlaybackMs)
        assertEquals(3_500, stdVod.bufferForPlaybackAfterRebufferMs)

        // Trailer
        val trailer = StreamProbeUtils.computeBufferPolicy(isTrailer = true, isLowRam = true)
        assertEquals(3_000, trailer.minBufferMs)
        assertEquals(12_000, trailer.maxBufferMs)
        assertEquals(800, trailer.bufferForPlaybackMs)
        assertEquals(2_500, trailer.bufferForPlaybackAfterRebufferMs)

        // Probe HTTP 200 & 206 accepted; error codes rejected
        assertTrue(StreamProbeUtils.isAcceptedProbeStatus(200))
        assertTrue(StreamProbeUtils.isAcceptedProbeStatus(206))
        assertFalse(StreamProbeUtils.isAcceptedProbeStatus(403))
        assertFalse(StreamProbeUtils.isAcceptedProbeStatus(404))
        assertFalse(StreamProbeUtils.isAcceptedProbeStatus(410))
        assertFalse(StreamProbeUtils.isAcceptedProbeStatus(416))
        assertFalse(StreamProbeUtils.isAcceptedProbeStatus(500))

        // Redirect fallback status codes
        assertTrue(StreamProbeUtils.shouldFallbackFromRedirectUrl(401))
        assertTrue(StreamProbeUtils.shouldFallbackFromRedirectUrl(403))
        assertTrue(StreamProbeUtils.shouldFallbackFromRedirectUrl(404))
        assertTrue(StreamProbeUtils.shouldFallbackFromRedirectUrl(410))
        assertFalse(StreamProbeUtils.shouldFallbackFromRedirectUrl(200))
        assertFalse(StreamProbeUtils.shouldFallbackFromRedirectUrl(500))
        assertFalse(StreamProbeUtils.shouldFallbackFromRedirectUrl(503))
    }

    @Test
    fun playbackSessionMetricsBuildsSanitizedDecoderFailureDetailPayload() {
        val metrics = PlaybackSessionMetrics(
            mode = "vod",
            contentId = "tt15239678",
            title = "Duna: Parte Dois",
            mediaType = "movie",
            isLowRam = true,
            isUserCustomHost = false
        )
        metrics.onVideoFormatChanged(
            width = 3840,
            height = 2160,
            mimeType = "video/hevc",
            codecs = "hvc1.2.4.L150.B0"
        )
        metrics.onAudioFormatChanged("audio/eac3")

        val payload = metrics.buildDecoderFailurePayload(
            errorCode = "ERROR_CODE_DECODING_FAILED",
            rawMirrorHost = "https://user:pass@pixeldrain.com/api/file/abc?token=secret"
        )
        assertEquals("ERROR_CODE_DECODING_FAILED", payload.getString("errorCode"))
        assertEquals("video/hevc", payload.getString("mimeType"))
        assertEquals("hvc1.2.4.L150.B0", payload.getString("codecs"))
        assertEquals(3840, payload.getInt("width"))
        assertEquals(2160, payload.getInt("height"))
        assertEquals("audio/eac3", payload.getString("audioMimeType"))
        assertEquals("pixeldrain.com", payload.getString("mirrorHost"))
        assertTrue(payload.getBoolean("isLowRam"))
        assertEquals("tt15239678", payload.getString("contentId"))

        // Private custom host must collapse strictly to "custom_host"
        val customMetrics = PlaybackSessionMetrics(
            mode = "vod",
            contentId = "tt15239678",
            title = "Duna",
            mediaType = "movie",
            isLowRam = true,
            isUserCustomHost = true
        )
        val customPayload = customMetrics.buildDecoderFailurePayload(
            errorCode = "ERROR_CODE_DECODING_FAILED",
            rawMirrorHost = "https://privado.meudominio.net/movie.mkv"
        )
        assertEquals("custom_host", customPayload.getString("mirrorHost"))
        assertEquals("unknown", customPayload.getString("mimeType"))
    }

    @Test
    fun buildSanitizedAddonsTriedMasksPrivateAddonsAndPreservesPublicLabels() {
        val result = PlaybackSessionMetrics.buildSanitizedAddonsTried(
            sourceManifestUrl = "https://meu-addon-privado.example.org/token123/manifest.json",
            addonNames = listOf("Nuvio Streams", "MinhaFlix BR", "Nuvio Streams"),
            mirrorFallbackKeys = listOf("pixeldrain.com")
        )
        assertEquals(listOf("custom_host", "nuvio_streams", "minhaflix_br"), result)

        // When only mirror fallback keys exist (e.g. blank addon names & blank manifest)
        val fallbackOnly = PlaybackSessionMetrics.buildSanitizedAddonsTried(
            sourceManifestUrl = "",
            addonNames = listOf("", "   "),
            mirrorFallbackKeys = listOf("https://cdn.public-mirror.org/v.mp4", "192.168.1.50")
        )
        assertEquals(listOf("cdn.public-mirror.org", "custom_host"), fallbackOnly)
    }
}
