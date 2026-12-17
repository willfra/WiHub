package com.wihub.tv

import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import com.wihub.tv.data.PlaylistConfig
import com.wihub.tv.iptv.ChannelDeduplicator
import com.wihub.tv.iptv.IptvDatabase
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.iptv.LiveChannel
import com.wihub.tv.player.PlaybackSessionMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackAndIptvAuditTests {

    @Test
    fun playbackSessionMetricsMeasuresTtffBreakdownRealWatchedTimeRebuffersAndIsIdempotent() {
        var now = 100_000L
        val metrics = PlaybackSessionMetrics(
            mode = "vod",
            contentId = "tt1234567",
            title = "Filme Teste",
            mediaType = "movie",
            originSurface = "home_hero",
            isLowRam = true,
            clockMs = { now }
        )

        // 1. Resolve streams (600ms) -> Probe (350ms) -> ExoPlayer prepare/buffer (1250ms) -> Total TTFF = 2200ms
        metrics.markSourceResolveStart()
        now += 600L
        metrics.markSourceResolveEnd()

        metrics.markProbeStart()
        now += 350L
        metrics.markProbeEnd()

        metrics.markPlayerPrepareStart("https://user:pass@cdn.mirror.org/video.mp4?token=secret")
        metrics.onPlaybackStateChanged(Player.STATE_BUFFERING, playWhenReady = true) // pre-reveal: NOT a rebuffer
        now += 1_250L
        metrics.onFirstFrameRendered()
        metrics.onPlaybackStateChanged(Player.STATE_READY, playWhenReady = true)
        metrics.onVideoFormatChanged(1920, 1080)
        metrics.subtitleMode = PlaybackSessionMetrics.SUBTITLE_EXTERNAL

        assertEquals(2_200, metrics.ttffMs)
        assertEquals(1_250, metrics.playerBufferMs)
        assertEquals(0, metrics.rebufferCount)

        // 2. Real playback for 10s
        metrics.onIsPlayingChanged(true)
        now += 10_000L

        // 3. User pauses for 30s -> must NOT count towards watchedMs or rebuffers
        metrics.onIsPlayingChanged(false)
        metrics.onPlaybackStateChanged(Player.STATE_BUFFERING, playWhenReady = false)
        now += 30_000L
        assertEquals(0, metrics.rebufferCount)

        // 4. User seeks -> brief buffering within 3s window must NOT count as a rebuffer
        metrics.markUserSeek()
        metrics.onPlaybackStateChanged(Player.STATE_BUFFERING, playWhenReady = true)
        now += 1_500L
        metrics.onPlaybackStateChanged(Player.STATE_READY, playWhenReady = true)
        assertEquals(0, metrics.rebufferCount)

        // 5. Real playback resumes for 5s, then real stall/rebuffer for 4s (past seek ignore window)
        metrics.onIsPlayingChanged(true)
        now += 5_000L
        metrics.onIsPlayingChanged(false)
        metrics.onPlaybackStateChanged(Player.STATE_BUFFERING, playWhenReady = true)
        now += 4_000L
        metrics.onPlaybackStateChanged(Player.STATE_READY, playWhenReady = true)
        metrics.onIsPlayingChanged(true)
        now += 3_000L
        metrics.onIsPlayingChanged(false)

        // Total real watched time = 10s + 5s + 3s = 18s (30s pause + 1.5s seek + 4s rebuffer excluded!)
        assertEquals(18_000L, metrics.watchedMs)
        assertEquals(1, metrics.rebufferCount)
        assertEquals(4_000, metrics.rebufferMs)

        // 6. Idempotent emission: first call emits JSON, second/third calls return null
        val payload = metrics.finishAndBuildPayload()
        assertNotNull(payload)
        assertNull(metrics.finishAndBuildPayload())
        assertNull(metrics.finishAndBuildPayload())

        assertEquals("vod", payload!!.getString("mode"))
        assertEquals("cdn.mirror.org", payload.getString("sourceHost"))
        assertEquals(2_200, payload.getInt("ttffMs"))
        assertEquals(600, payload.getInt("sourceResolveMs"))
        assertEquals(350, payload.getInt("probeMs"))
        assertEquals(1_250, payload.getInt("playerBufferMs"))
        assertEquals("external", payload.getString("subtitleMode"))
        assertEquals(18_000L, payload.getLong("watchedMs"))
        assertEquals(1, payload.getInt("rebufferCount"))
        assertEquals(4_000, payload.getInt("rebufferMs"))
        assertEquals("1080p", payload.getString("videoResolution"))
        assertFalse(payload.getBoolean("abandonedBeforePlay"))
    }

    @Test
    fun playbackSessionMetricsDetectsAbandonmentAndMasksCustomHost() {
        var now = 50_000L
        val metrics = PlaybackSessionMetrics(
            mode = "live",
            contentId = "ch_priv_1",
            title = "Canal Privado",
            mediaType = "live",
            isUserCustomHost = true,
            isUserCustomAddon = true,
            clockMs = { now }
        )
        metrics.addonId = "https://painel-privado.net/m3u?user=abc&pass=123"
        metrics.markPlayerPrepareStart("https://secret-stream.priv.net/live/123.ts", customHost = true)
        now += 6_000L
        // User hits Back before first frame renders -> abandonedBeforePlay = true
        val payload = metrics.finishAndBuildPayload()!!
        assertTrue(payload.getBoolean("abandonedBeforePlay"))
        assertEquals("custom_host", payload.getString("sourceHost"))
        assertEquals("custom_host", payload.getString("addonId"))
        assertFalse(payload.has("ttffMs"))
    }

    @Test
    fun subtitleMimeTypeResolverHandlesVttAssTtmlAndSrt() {
        assertEquals(MimeTypes.TEXT_VTT, PlaybackSessionMetrics.resolveSubtitleMimeType("https://subs.example.com/movie.vtt?sig=1"))
        assertEquals(MimeTypes.TEXT_VTT, PlaybackSessionMetrics.resolveSubtitleMimeType("https://subs.example.com/movie.WEBVTT"))
        assertEquals(MimeTypes.TEXT_SSA, PlaybackSessionMetrics.resolveSubtitleMimeType("https://subs.example.com/anime.ass"))
        assertEquals(MimeTypes.TEXT_SSA, PlaybackSessionMetrics.resolveSubtitleMimeType("https://subs.example.com/anime.ssa"))
        assertEquals(MimeTypes.APPLICATION_TTML, PlaybackSessionMetrics.resolveSubtitleMimeType("https://subs.example.com/cap.ttml"))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, PlaybackSessionMetrics.resolveSubtitleMimeType("https://subs.example.com/movie.srt"))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, PlaybackSessionMetrics.resolveSubtitleMimeType("https://opensubtitles-v3.strem.io/download/12345"))
    }

    @Test
    fun channelDeduplicatorPreservesPerBackupHeadersAndDemotesDynamicDeadHosts() {
        val urlDead = "https://stream.dead-tv.example.org/channel1.m3u8"
        val urlHealthy = "https://healthy.cdn.org/channel1.m3u8"
        val urlBackup = "https://backup.protected.net/channel1.m3u8"

        val chDead = LiveChannel(
            id = "c1",
            playlistName = "Pluto TV Brasil",
            tvgId = "globo.br",
            name = "Globo HD",
            groupTitle = "Abertos",
            logoUrl = "https://img.example.com/globo.png",
            streamUrl = urlDead,
            httpHeaders = mapOf("Referer" to "https://pluto.tv")
        )
        val chHealthy = LiveChannel(
            id = "c2",
            playlistName = "Free-TV Brasil",
            tvgId = "globo.br",
            name = "Globo FHD",
            groupTitle = "Abertos",
            logoUrl = "",
            streamUrl = urlHealthy,
            httpHeaders = mapOf("User-Agent" to "FreeTvUA/1.0")
        )
        val chBackup = LiveChannel(
            id = "c3",
            playlistName = "IPTV-org Brasil",
            tvgId = "",
            name = "Globo [BR]",
            groupTitle = "Abertos",
            logoUrl = "",
            streamUrl = urlBackup,
            httpHeaders = mapOf("Referer" to "https://protected.net/", "Origin" to "https://protected.net")
        )

        val merged = ChannelDeduplicator.mergeAndDeduplicate(
            channels = listOf(chDead, chHealthy, chBackup),
            epgChannelIds = setOf("globo.br"),
            deadHosts = setOf("otteravision.com", "dead-tv.example.org")
        )

        assertEquals(1, merged.size)
        val ch = merged.first()
        // Dynamic dead host from remoteRules is pushed to the very end
        assertEquals(urlHealthy, ch.streamUrl)
        assertEquals(listOf(urlBackup, urlDead), ch.backupUrls)

        // Each URL retains its OWN dedicated HTTP headers for failover
        assertEquals(mapOf("User-Agent" to "FreeTvUA/1.0"), ch.headersForUrl(urlHealthy))
        assertEquals(
            mapOf("Referer" to "https://protected.net/", "Origin" to "https://protected.net"),
            ch.headersForUrl(urlBackup)
        )
        assertEquals(mapOf("Referer" to "https://pluto.tv"), ch.headersForUrl(urlDead))

        // Roundtrip serialization for SQLite backup_headers column
        val encoded = IptvDatabase.encodeBackupHeadersJson(ch.backupHeaders)
        assertTrue(encoded.isNotBlank())
        val decoded = IptvDatabase.decodeBackupHeadersJson(encoded)
        assertEquals(ch.backupHeaders, decoded)
    }

    @Test
    fun iptvSyncProtectsAgainstPartialOutageAndTotalFailure() {
        val pl1 = PlaylistConfig("Pluto TV Brasil", "https://example.com/pluto.m3u")
        val pl2 = PlaylistConfig("Samsung TV Plus Brasil", "https://example.com/samsung.m3u")
        val pl3 = PlaylistConfig("Free-TV Brasil", "https://example.com/freetv.m3u")
        val playlists = listOf(pl1, pl2, pl3)

        val cached = listOf(
            LiveChannel("p1", pl1.name, "t1", "Pluto 1", "Filmes", "", "https://a/1.m3u8", sourcePlaylistUrl = pl1.m3uUrl),
            LiveChannel("p2", pl1.name, "t2", "Pluto 2", "Filmes", "", "https://a/2.m3u8", sourcePlaylistUrl = pl1.m3uUrl),
            LiveChannel("s1", pl2.name, "t3", "Samsung 1", "News", "", "https://b/1.m3u8", sourcePlaylistUrl = pl2.m3uUrl),
            LiveChannel("f1", pl3.name, "t4", "FreeTV 1", "Abertos", "", "https://c/1.m3u8", sourcePlaylistUrl = pl3.m3uUrl)
        )

        // Partial outage: pl2 & pl3 fail (null), only pl1 succeeds -> cached channels of pl2 & pl3 are preserved!
        val freshPl1 = listOf(
            LiveChannel("p1n", pl1.name, "t1", "Pluto 1 Novo", "Filmes", "", "https://a/1n.m3u8", sourcePlaylistUrl = pl1.m3uUrl)
        )
        val partial = IptvRepository.mergeSyncedPlaylistsSafely(
            requestedPlaylists = playlists,
            fetchedByPlaylistUrl = mapOf(pl1.m3uUrl to freshPl1, pl2.m3uUrl to null, pl3.m3uUrl to null),
            previousCachedChannels = cached,
            playlistsSignatureChanged = false
        )
        assertTrue(partial.shouldReplaceDatabase)
        assertEquals(2, partial.failedPlaylistsCount)
        assertEquals(2, partial.preservedFromCacheCount)
        assertEquals(3, partial.combinedChannels.size)
        assertTrue(partial.combinedChannels.any { it.id == "s1" })
        assertTrue(partial.combinedChannels.any { it.id == "f1" })

        // Total outage: all playlists fail -> NEVER wipe the database
        val totalFail = IptvRepository.mergeSyncedPlaylistsSafely(
            requestedPlaylists = playlists,
            fetchedByPlaylistUrl = mapOf(pl1.m3uUrl to null, pl2.m3uUrl to null, pl3.m3uUrl to null),
            previousCachedChannels = cached,
            playlistsSignatureChanged = false
        )
        assertFalse(totalFail.shouldReplaceDatabase)
        assertEquals(3, totalFail.failedPlaylistsCount)
        assertEquals(4, totalFail.combinedChannels.size)
    }
}
