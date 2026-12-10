package com.wihub.tv

import androidx.media3.common.MimeTypes
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.StremioAddonClient
import com.wihub.tv.data.AddonConfig
import com.wihub.tv.iptv.ChannelDeduplicator
import com.wihub.tv.iptv.LiveChannel
import com.wihub.tv.iptv.M3uParser
import com.wihub.tv.network.NetworkModule
import com.wihub.tv.network.NetworkModule.awaitString
import com.wihub.tv.player.CodecProfileInfo
import com.wihub.tv.player.DeviceCodecCapabilities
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
    }

    @Test
    fun networkClientsIsolateDispatchersDisableStreamCacheAndShareCookies() {
        assertNull(NetworkModule.stremioStreamClient.cache)
        assertEquals(20_000, NetworkModule.stremioStreamClient.readTimeoutMillis)
        assertEquals(10_000, NetworkModule.stremioStreamClient.connectTimeoutMillis)
        assertNotSame(NetworkModule.stremioClient.dispatcher, NetworkModule.stremioStreamClient.dispatcher)

        assertNull(NetworkModule.playbackClient.cache)
        assertEquals(22_000, NetworkModule.playbackClient.readTimeoutMillis)
        assertEquals(14_000, NetworkModule.playbackClient.connectTimeoutMillis)
        assertNotSame(NetworkModule.stremioClient.dispatcher, NetworkModule.playbackClient.dispatcher)
        assertTrue(NetworkModule.playbackClient.cookieJar !== CookieJar.NO_COOKIES)
        assertEquals(NetworkModule.playbackClient.cookieJar, NetworkModule.probeClient.cookieJar)
        assertEquals(6_000, NetworkModule.probeClient.readTimeoutMillis)
        assertEquals(5_000, NetworkModule.probeClient.connectTimeoutMillis)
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
                NetworkModule.stremioStreamClient.awaitString(
                    Request.Builder().url("http://127.0.0.1:$port/stream/movie/tt1.json").build()
                )
            }
            worker.join(3_000)
            assertNull(result)
        }
    }

    @Test
    fun stremioClientForcesNetworkOnStreamsAndFallsBackForNonTtIds() {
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

            val client = StremioAddonClient()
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
    fun stremioBaseUrlEndpointUrlAndProxyHeadersPreserveQueryAndHeaders() {
        val manifestWithQuery = "https://addon.example.com/custom/manifest.json?key=abc123"
        assertEquals("https://addon.example.com/custom", StremioAddonClient.baseUrl(manifestWithQuery))
        assertEquals(
            "https://addon.example.com/custom/stream/movie/tt0133093.json?key=abc123",
            StremioAddonClient.endpointUrl(manifestWithQuery, "stream/movie/tt0133093.json")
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
        val parsed = StremioAddonClient.parseStreamsJson(json, "FenixFlix")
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
}
