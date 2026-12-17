package com.wihub.tv

import androidx.media3.common.MimeTypes
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.data.AddonConfig
import com.wihub.tv.iptv.ChannelDeduplicator
import com.wihub.tv.iptv.LiveChannel
import com.wihub.tv.iptv.M3uParser
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitString
import com.wihub.tv.player.CodecProfileInfo
import com.wihub.tv.player.CreditsSegmentsClient
import com.wihub.tv.player.DeviceCodecCapabilities
import com.wihub.tv.player.EpisodeTransitionGuard
import com.wihub.tv.player.PlaybackCreditsPolicy
import com.wihub.tv.player.PlayerActivity
import com.wihub.tv.player.StreamProbeUtils
import kotlinx.coroutines.runBlocking
import okhttp3.CookieJar
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class PlaybackRegressionTests {

    @After
    fun tearDown() {
        NetworkModule.clearPlaybackCookies()
        PlayerActivity.SessionHolder.clearAllServerFailures()
        CreditsSegmentsClient.clearCache()
    }

    @Test
    fun networkClientsIsolateDispatchersDisableStreamCacheAndShareCookies() {
        assertNull(NetworkModule.streamClient.cache)
        assertEquals(20_000, NetworkModule.streamClient.readTimeoutMillis)
        assertEquals(10_000, NetworkModule.streamClient.connectTimeoutMillis)
        assertNotSame(NetworkModule.catalogClient.dispatcher, NetworkModule.streamClient.dispatcher)

        assertNull(NetworkModule.playbackClient.cache)
        assertEquals(22_000, NetworkModule.playbackClient.readTimeoutMillis)
        assertEquals(14_000, NetworkModule.playbackClient.connectTimeoutMillis)
        assertNotSame(NetworkModule.catalogClient.dispatcher, NetworkModule.playbackClient.dispatcher)
        assertTrue(NetworkModule.playbackClient.cookieJar !== CookieJar.NO_COOKIES)
        assertEquals(NetworkModule.playbackClient.cookieJar, NetworkModule.probeClient.cookieJar)
        assertEquals(2_500, NetworkModule.probeClient.readTimeoutMillis)
        assertEquals(2_500, NetworkModule.probeClient.connectTimeoutMillis)
        assertEquals(2_500, NetworkModule.probeClient.callTimeoutMillis)
    }

    @Test
    fun sessionCookieJarPersistsCookiesFromProbeClientToPlaybackClient() {
        val observedCookieHeader = mutableListOf<String>()
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(start = true) {
                repeat(2) { idx ->
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        var cookieLine = ""
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Cookie:", ignoreCase = true)) {
                                cookieLine = line.substringAfter(':').trim()
                            }
                        }
                        if (idx == 1) observedCookieHeader.add(cookieLine)
                        val body = if (idx == 0) "ok-set-cookie" else "ok-with-cookie"
                        val resp = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            if (idx == 0) {
                                append("Set-Cookie: wihub_tok=xyz987; Path=/\r\n")
                            }
                            append("Content-Length: ${body.length}\r\n")
                            append("Connection: close\r\n\r\n")
                            append(body)
                        }
                        sock.getOutputStream().write(resp.toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            }

            runBlocking {
                val first = NetworkModule.probeClient.awaitString(
                    Request.Builder().url("http://127.0.0.1:$port/probe").build()
                )
                assertEquals("ok-set-cookie", first)

                val second = NetworkModule.playbackClient.awaitString(
                    Request.Builder().url("http://127.0.0.1:$port/video.mp4").build()
                )
                assertEquals("ok-with-cookie", second)
            }
            worker.join(3_000)
        }
        assertEquals(listOf("wihub_tok=xyz987"), observedCookieHeader)
    }

    @Test
    fun awaitStringLogsHttpErrorWithoutThrowingInJvmTests() {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(start = true) {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(resp.toByteArray())
                    sock.getOutputStream().flush()
                }
            }
            val result = runBlocking {
                NetworkModule.streamClient.awaitString(
                    Request.Builder().url("http://127.0.0.1:$port/stream/movie/tt1.json").build()
                )
            }
            worker.join(3_000)
            assertNull(result)
        }
    }

    @Test
    fun catalogClientForcesNetworkOnStreamsAndFallsBackForNonTtIds() {
        val hitCount = AtomicInteger(0)
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(start = true) {
                repeat(4) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: return@repeat
                    sock.use {
                        val reader = BufferedReader(InputStreamReader(it.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val n = hitCount.incrementAndGet()
                        val body = when {
                            requestLine.contains("/primary/") -> """{"streams":[]}"""
                            requestLine.contains("/secondary/") ->
                                """{"streams":[{"name":"Backup 1080p","url":"https://cdn.example/v$n.mp4"}]}"""
                            else ->
                                """{"streams":[{"name":"Live 1080p","url":"https://cdn.example/token$n.mp4"}]}"""
                        }
                        val resp = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/json\r\n")
                            append("Cache-Control: private, max-age=3600\r\n")
                            append("Content-Length: ${body.toByteArray().size}\r\n")
                            append("Connection: close\r\n\r\n")
                            append(body)
                        }
                        it.getOutputStream().write(resp.toByteArray())
                        it.getOutputStream().flush()
                    }
                }
            }

            val client = AddonCatalogClient()
            val ttAddon = AddonConfig("LocalTT", "http://127.0.0.1:$port/tt/manifest.json", enabled = true)
            val s1 = runBlocking { client.fetchStreamsFromAddons(listOf(ttAddon), "movie", "tt1234567") }
            val s2 = runBlocking { client.fetchStreamsFromAddons(listOf(ttAddon), "movie", "tt1234567") }
            assertEquals("https://cdn.example/token1.mp4", s1.first().directHttpUrl)
            assertEquals("https://cdn.example/token2.mp4", s2.first().directHttpUrl)

            val primaryAddon = AddonConfig("Primary", "http://127.0.0.1:$port/primary/manifest.json", enabled = true)
            val secondaryAddon = AddonConfig("Secondary", "http://127.0.0.1:$port/secondary/manifest.json", enabled = true)
            val nonTt = runBlocking {
                client.fetchStreamsFromAddons(
                    addons = listOf(primaryAddon, secondaryAddon),
                    type = "movie",
                    mediaId = "tmdb:999",
                    preferredSourceManifestUrl = primaryAddon.manifestUrl
                )
            }
            worker.join(3_000)
            assertEquals(1, nonTt.size)
            assertEquals("Backup 1080p", nonTt.first().title)
        }
    }

    @Test
    fun addonBaseUrlEndpointUrlAndProxyHeadersPreserveQueryAndHeaders() {
        val manifestWithQuery = "https://addon.example.com/custom/manifest.json?key=abc123"
        assertEquals("https://addon.example.com/custom", AddonCatalogClient.baseUrl(manifestWithQuery))
        assertEquals(
            "https://addon.example.com/custom/stream/movie/tt0133093.json?key=abc123",
            AddonCatalogClient.endpointUrl(manifestWithQuery, "stream/movie/tt0133093.json")
        )

        val json = """
            {
              "streams": [
                {
                  "name": "FenixFlix 1080p",
                  "title": "Dublado · Zeus",
                  "url": "https://proxy.example.com/video",
                  "behaviorHints": {
                    "proxyHeaders": {
                      "request": {
                        "Referer": "https://embed.example.com/",
                        "User-Agent": "CustomPlayer/2.0"
                      }
                    }
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = AddonCatalogClient.parseStreamsJson(json, "FenixFlix")
        assertEquals(1, parsed.size)
        assertEquals("https://embed.example.com/", parsed[0].httpHeaders["Referer"])
        assertEquals("CustomPlayer/2.0", parsed[0].httpHeaders["User-Agent"])
    }

    @Test
    fun streamProbeUtilsHandlesBomNonMediaPayloadsSkipRulesAndDashAvailability() {
        assertTrue(StreamProbeUtils.shouldSkipPreProbe("https://cdn.example.com/movie.mp4?token=1"))
        assertTrue(StreamProbeUtils.shouldSkipPreProbe("https://cdn.example.com/master.m3u8"))
        assertTrue(StreamProbeUtils.shouldSkipPreProbe("https://cdn.example.com/live?output=m3u8"))
        assertFalse(StreamProbeUtils.shouldSkipPreProbe("https://hub.fenixhub.online/r/abc123"))

        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            StreamProbeUtils.detectMimeType("https://hub/r/123", "text/plain", "\uFEFF#EXTM3U\n#EXT-X-VERSION:3")
        )
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            StreamProbeUtils.detectMimeType("https://cdn/hls?format=hls", "", "")
        )
        assertNull(
            StreamProbeUtils.detectMimeType("https://cdn/manifest.mpd", "application/dash+xml", "<MPD>", dashSupported = false)
        )
        assertEquals(
            MimeTypes.APPLICATION_MPD,
            StreamProbeUtils.detectMimeType("https://cdn/manifest.mpd", "application/dash+xml", "<MPD>", dashSupported = true)
        )

        assertTrue(StreamProbeUtils.isNonMediaPayload("text/html; charset=utf-8", "<html><body>403</body></html>"))
        assertTrue(StreamProbeUtils.isNonMediaPayload("application/json", """{"error":"expired"}"""))
        assertTrue(StreamProbeUtils.isNonMediaPayload("text/xml", "<Error><Code>AccessDenied</Code></Error>"))
        assertTrue(StreamProbeUtils.isNonMediaPayload("text/plain", "File not found"))
        assertFalse(StreamProbeUtils.isNonMediaPayload("text/plain", "\uFEFF#EXTM3U\n#EXTINF:-1,Stream"))
        assertFalse(StreamProbeUtils.isNonMediaPayload("video/mp4", ""))

        assertTrue(
            StreamProbeUtils.hasVolatileRedirectToken(
                "https://hub/r/123",
                "https://edge.example/v.mp4?hdnts=exp=123~hmac=abc"
            )
        )
    }

    @Test
    fun sessionHolderDemotesAfterThresholdExpiresOnTtlAndClearsOnReady() {
        val t0 = 1_000_000L
        PlayerActivity.SessionHolder.recordServerFailure("zeus", hardConfirmed = false, nowMs = t0)
        assertFalse("zeus" in PlayerActivity.SessionHolder.failedServersSnapshot(t0 + 1_000L))

        PlayerActivity.SessionHolder.recordServerFailure("zeus", hardConfirmed = false, nowMs = t0 + 2_000L)
        assertTrue("zeus" in PlayerActivity.SessionHolder.failedServersSnapshot(t0 + 3_000L))
        assertFalse("zeus" in PlayerActivity.SessionHolder.failedServersSnapshot(t0 + 6 * 60_000L))

        PlayerActivity.SessionHolder.recordServerFailure("crown", hardConfirmed = true, nowMs = t0)
        assertTrue("crown" in PlayerActivity.SessionHolder.failedServersSnapshot(t0 + 1_000L))
        PlayerActivity.SessionHolder.clearServerFailure("crown")
        assertFalse("crown" in PlayerActivity.SessionHolder.failedServersSnapshot(t0 + 1_000L))
    }

    @Test
    fun deviceCodecCapabilitiesInspectsMt5867ProfileAndDemotesIncompatible4kAndAudio() {
        val mt5867Codecs = listOf(
            CodecProfileInfo("OMX.MS.HEVC.Decoder", "video/hevc", false, false, 1920, 1088, false, listOf(1 to 8192)),
            CodecProfileInfo("OMX.MS.AVC.Decoder", "video/avc", false, false, 1920, 1088, false),
            CodecProfileInfo("OMX.MS.FLV.Decoder", "video/flv", false, false, 32768, 32768, true),
            CodecProfileInfo("c2.android.hevc.decoder", "video/hevc", false, true, 2048, 2048, false),
            CodecProfileInfo("OMX.MTK.AUDIO.DECODER.AC3", "audio/ac3", false, false, 0, 0, false)
        )
        val tvCaps = DeviceCodecCapabilities.evaluateCapabilities(mt5867Codecs, isLowRam = true)
        assertFalse(tvCaps.supports4kVideo)
        assertFalse(tvCaps.supportsDtsAudio)
        assertFalse(tvCaps.supportsTrueHdAudio)
        assertEquals(1920, tvCaps.maxVideoWidth)
        assertEquals(1088, tvCaps.maxVideoHeight)

        val uhd4kCodecs = listOf(
            CodecProfileInfo(
                "OMX.qcom.video.decoder.hevc",
                "video/hevc",
                false,
                false,
                3840,
                2160,
                true,
                listOf(2 to 65536)
            ),
            CodecProfileInfo("OMX.qcom.audio.decoder.dts", "audio/vnd.dts", false, false, 0, 0, false)
        )
        val uhdCaps = DeviceCodecCapabilities.evaluateCapabilities(uhd4kCodecs, isLowRam = false)
        assertTrue(uhdCaps.supports4kVideo)
        assertTrue(uhdCaps.supportsHevc4k)
        assertTrue(uhdCaps.supportsHevcMain10_4k)
        assertTrue(uhdCaps.supportsDtsAudio)

        val cam = ResolvedStream("Fenix", "FenixFlix HDCAM · Dublado", "https://hub/cam", null)
        val uhd = ResolvedStream("Fenix", "FenixFlix 4K · Dublado · Farah", "https://hub/4k", null)
        val dts1080 = ResolvedStream("Fenix", "FenixFlix 1080p · DTS-HD · Badger", "https://hub/dts", null)
        val hd1080 = ResolvedStream("Fenix", "FenixFlix 1080p · Dublado · Zeus", "https://hub/1080", null)

        val rankedForTv = ResolvedStream.prioritizeStreams(
            streams = listOf(cam, uhd, dts1080, hd1080),
            supports4k = tvCaps.supports4kVideo,
            supportsDts = tvCaps.supportsDtsAudio,
            supportsTrueHd = tvCaps.supportsTrueHdAudio
        )
        assertEquals("https://hub/1080", rankedForTv[0].directHttpUrl)
        assertEquals("https://hub/cam", rankedForTv.last().directHttpUrl)

        val explicit4k = ResolvedStream.prioritizeStreams(
            streams = listOf(hd1080, uhd, cam),
            preferredUrl = "https://hub/4k",
            supports4k = false
        )
        assertEquals("https://hub/4k", explicit4k[0].directHttpUrl)
    }

    @Test
    fun m3uParserExtractsHeadersAndChannelDeduplicatorDemotesDeadOtteravisionHost() {
        val m3u = """
            ${'\uFEFF'}#EXTM3U
            #EXTINF:-1 tvg-id="Canal1.br" tvg-logo="https://img/c1.png" group-title="Variedades",Canal 1
            #EXTVLCOPT:http-user-agent=VLC/3.0
            #EXTVLCOPT:http-referrer=https://ref.example/
            #EXTVLCOPT:http-origin=https://orig.example
            https://live.example/c1.m3u8
            #EXTINF:-1 tvg-id="Canal2.br" group-title="Filmes",Canal 2
            #KODIPROP:inputstream.adaptive.stream_headers=User-Agent=Kodi%20Agent&Cookie=tok%3D123
            https://live.example/c2.m3u8
        """.trimIndent()

        val parsed = M3uParser.parse(ByteArrayInputStream(m3u.toByteArray(Charsets.UTF_8)), "Custom")
        assertEquals(2, parsed.size)
        assertEquals("VLC/3.0", parsed[0].httpHeaders["User-Agent"])
        assertEquals("https://ref.example/", parsed[0].httpHeaders["Referer"])
        assertEquals("https://orig.example", parsed[0].httpHeaders["Origin"])
        assertEquals("Kodi Agent", parsed[1].httpHeaders["User-Agent"])
        assertEquals("tok=123", parsed[1].httpHeaders["Cookie"])

        val deadSamsung = LiveChannel(
            id = "s1",
            playlistName = "Samsung TV Plus Brasil",
            tvgId = "Record.br",
            name = "Record News",
            groupTitle = "Notícias",
            logoUrl = "https://logo/r.png",
            streamUrl = "https://dead.otteravision.com/record.m3u8"
        )
        val liveBackup = LiveChannel(
            id = "f1",
            playlistName = "Free-TV Brasil",
            tvgId = "Record.br",
            name = "Record News HD",
            groupTitle = "Brasil",
            logoUrl = "https://logo/r2.png",
            streamUrl = "https://live.freetv.example/record.m3u8",
            httpHeaders = mapOf("Referer" to "https://freetv.example/")
        )

        val merged = ChannelDeduplicator.mergeAndDeduplicate(
            listOf(deadSamsung, liveBackup),
            epgChannelIds = setOf("Record.br")
        )
        assertEquals(1, merged.size)
        assertEquals("https://live.freetv.example/record.m3u8", merged[0].streamUrl)
        assertEquals(listOf("https://dead.otteravision.com/record.m3u8"), merged[0].backupUrls)
        assertEquals("https://freetv.example/", merged[0].httpHeaders["Referer"])
    }

    @Test
    fun playbackCreditsPolicyHandlesMoviesSeriesAndRealCreditsTimestamps() {
        val min = 60_000L

        // sanitizeCreditsStartMs for series (80%..99% and remaining <= 5 min)
        val ep45 = 45L * min
        assertEquals(42L * min, PlaybackCreditsPolicy.sanitizeCreditsStartMs("series", ep45, 42L * min))
        assertNull(PlaybackCreditsPolicy.sanitizeCreditsStartMs("series", ep45, 35L * min)) // < 80% & > 5m remaining
        assertNull(PlaybackCreditsPolicy.sanitizeCreditsStartMs("series", ep45, 39L * min)) // 86% but 6m remaining (> 5m)
        assertNull(PlaybackCreditsPolicy.sanitizeCreditsStartMs("series", ep45, (ep45 * 0.995).toLong())) // > 99%

        // sanitizeCreditsStartMs for movies (82%..99% and remaining <= 15 min)
        val movie120 = 120L * min
        assertEquals(110L * min, PlaybackCreditsPolicy.sanitizeCreditsStartMs("movie", movie120, 110L * min))
        assertNull(PlaybackCreditsPolicy.sanitizeCreditsStartMs("movie", movie120, 95L * min)) // < 82% & 25m remaining
        assertNull(PlaybackCreditsPolicy.sanitizeCreditsStartMs("movie", movie120, 102L * min)) // 85% but 18m remaining (> 15m)
        assertNull(PlaybackCreditsPolicy.sanitizeCreditsStartMs("movie", movie120, 0L))

        // resolveNextEpisodePromptMs: valid real credits <= 180s (clamped >= 15s) vs fallbacks (45s / 30s, never 25s)
        assertEquals(90_000L, PlaybackCreditsPolicy.resolveNextEpisodePromptMs(ep45, ep45 - 90_000L))
        assertEquals(15_000L, PlaybackCreditsPolicy.resolveNextEpisodePromptMs(20L * min, 20L * min - 12_000L))
        assertEquals(45_000L, PlaybackCreditsPolicy.resolveNextEpisodePromptMs(ep45, ep45 - 240_000L)) // 4m > 180s -> fallback 45s
        assertEquals(45_000L, PlaybackCreditsPolicy.resolveNextEpisodePromptMs(50L * min, null))
        assertEquals(30_000L, PlaybackCreditsPolicy.resolveNextEpisodePromptMs(22L * min, null))

        // isReachedCreditsOrCompleted: real valid credits trigger immediately; invalid credits ignored
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 107L * min, movie120, 106L * min))
        assertFalse(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 107L * min, movie120, 60L * min))

        // Long movie (>= 75 min): >= 92% OR (>= 90% && remaining <= 8 min)
        val movie80 = 80L * min
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 72L * min, movie80, null)) // 90% & 8 min left
        assertFalse(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 108L * min, movie120, null)) // 90% & 12 min left
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 111L * min, movie120, null)) // 92.5%

        // Short movie (< 75 min): >= 94%
        val movie60 = 60L * min
        assertFalse(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 55L * min, movie60, null)) // 91%
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("movie", 57L * min, movie60, null)) // 95%

        // Long series (>= 25 min): remaining <= 60s OR >= 94%
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("series", ep45 - 55_000L, ep45, null))
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("series", (ep45 * 0.945).toLong(), ep45, null))
        assertFalse(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("series", ep45 - 180_000L, ep45, null)) // 93.3%, 3m left

        // Short series (< 25 min): remaining <= 35s OR >= 95%
        val ep20 = 20L * min
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("series", ep20 - 30_000L, ep20, null))
        assertFalse(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("series", ep20 - 70_000L, ep20, null)) // 94.1%, 70s left
        assertTrue(PlaybackCreditsPolicy.isReachedCreditsOrCompleted("series", (ep20 * 0.955).toLong(), ep20, null))
    }

    @Test
    fun creditsSegmentsClientParsesQueriesPayloadsAndCachesLruResponses() {
        val seriesQ = CreditsSegmentsClient.parseMediaQuery("series", "tt0903747:1:2")
        assertEquals("tt0903747", seriesQ?.imdbId)
        assertEquals(1, seriesQ?.season)
        assertEquals(2, seriesQ?.episode)
        assertEquals(
            "https://api.theintrodb.org/v3/media?imdb_id=tt0903747&season=1&episode=2",
            CreditsSegmentsClient.buildRequestUrl(seriesQ!!)
        )

        val movieQ = CreditsSegmentsClient.parseMediaQuery("movie", "tt0816692")
        assertEquals("https://api.theintrodb.org/v3/media?imdb_id=tt0816692", CreditsSegmentsClient.buildRequestUrl(movieQ!!))

        assertNull(CreditsSegmentsClient.parseMediaQuery("series", "tt0903747"))
        assertNull(CreditsSegmentsClient.parseMediaQuery("movie", "tmdb:12345"))

        assertEquals(
            2_580_000L,
            CreditsSegmentsClient.parseCreditsStartMs("""{"credits":[{"start_ms":2580000,"end_ms":2640000}]}""")
        )
        assertNull(CreditsSegmentsClient.parseCreditsStartMs("""{"credits":[]}"""))
        assertNull(CreditsSegmentsClient.parseCreditsStartMs("""{"credits":[{"start_ms":0}]}"""))
        assertNull(CreditsSegmentsClient.parseCreditsStartMs("not-json"))

        val hits = AtomicInteger(0)
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = thread(start = true) {
                repeat(2) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: return@repeat
                    sock.use {
                        val reader = BufferedReader(InputStreamReader(it.getInputStream()))
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        hits.incrementAndGet()
                        val resp = if (reqLine.contains("imdb_id=tt0903747")) {
                            val body = """{"credits":[{"start_ms":2610000,"end_ms":2700000}]}"""
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        } else {
                            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        }
                        it.getOutputStream().write(resp.toByteArray())
                        it.getOutputStream().flush()
                    }
                }
            }

            val base = "http://127.0.0.1:$port"
            runBlocking {
                val first = CreditsSegmentsClient.fetchCreditsStartMs("series", "tt0903747:1:1", baseUrl = base)
                val cached = CreditsSegmentsClient.fetchCreditsStartMs("series", "tt0903747:1:1", baseUrl = base)
                assertEquals(2_610_000L, first)
                assertEquals(2_610_000L, cached)

                val missing = CreditsSegmentsClient.fetchCreditsStartMs("movie", "tt0000404", baseUrl = base)
                assertNull(missing)
            }
            worker.join(3_000)
            assertEquals(2, hits.get())
        }
    }

    @Test
    fun episodeTransitionGuardPreventsDoubleSkipDoubleClickStaleTokensAndLateErrors() {
        val guard = EpisodeTransitionGuard()
        var currentEpisodeIndex = 0

        // 1) Initial load of Ep 0
        val ep0Token = guard.onInitialLoadStarted()
        assertEquals(1L, ep0Token)
        assertFalse(guard.shouldHandlePlayerEnded())
        assertTrue(guard.shouldIgnoreLateError(streamsEmpty = true))
        guard.onVideoRevealed(ep0Token)
        assertTrue(guard.hasRevealedVideo)
        assertFalse(guard.isTransitioning)
        assertTrue(guard.shouldHandlePlayerEnded())

        // 2) User clicks "Próximo episódio" -> transitions to Ep 1
        val ep1Token = guard.tryBeginNextEpisode(fromEnded = false)
        assertEquals(2L, ep1Token)
        currentEpisodeIndex += 1
        assertEquals(1, currentEpisodeIndex)
        assertTrue(guard.isTransitioning)
        assertFalse(guard.hasRevealedVideo)

        // 3) Rapid double-click on "Próximo episódio" during transition -> blocked!
        assertNull(guard.tryBeginNextEpisode(fromEnded = false))
        assertEquals(1, currentEpisodeIndex)

        // 4) Late STATE_ENDED from Ep 0 while Ep 1 is still loading -> MUST be ignored (no 2x skip!)
        assertFalse(guard.shouldHandlePlayerEnded())
        assertNull(guard.tryBeginNextEpisode(fromEnded = true))
        assertEquals(1, currentEpisodeIndex)

        // 5) Late onPlayerError while Ep 1 streams are still empty -> ignored; once populated -> handled
        assertTrue(guard.shouldIgnoreLateError(streamsEmpty = true))
        assertFalse(guard.shouldIgnoreLateError(streamsEmpty = false))

        // 6) Stale coroutine completion from Ep 0 -> discarded
        assertFalse(guard.isCurrentSession(ep0Token))
        assertTrue(guard.isCurrentSession(ep1Token!!))
        guard.onVideoRevealed(ep0Token) // stale reveal ignored!
        assertFalse(guard.hasRevealedVideo)

        // 7) Ep 1 reveals -> transition completes; legitimate STATE_ENDED now advances to Ep 2
        guard.onVideoRevealed(ep1Token)
        assertTrue(guard.hasRevealedVideo)
        assertFalse(guard.isTransitioning)
        assertTrue(guard.shouldHandlePlayerEnded())

        val ep2Token = guard.tryBeginNextEpisode(fromEnded = true)
        assertEquals(3L, ep2Token)
        currentEpisodeIndex += 1
        assertEquals(2, currentEpisodeIndex)

        // 8) If Ep 2 fails all sources or hits CAM prompt, transition ends cleanly without enabling STATE_ENDED
        guard.onTransitionFailedOrPrompted(ep2Token!!)
        assertFalse(guard.isTransitioning)
        assertFalse(guard.hasRevealedVideo)
        assertFalse(guard.shouldHandlePlayerEnded())
    }
}
