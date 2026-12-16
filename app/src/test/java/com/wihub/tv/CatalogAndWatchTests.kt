package com.wihub.tv

import com.wihub.tv.catalog.CatalogAggregator
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.catalog.MediaItemSummary
import com.wihub.tv.catalog.MediaSortMode
import com.wihub.tv.catalog.ResolvedStream
import com.wihub.tv.catalog.StreamAudioProfile
import com.wihub.tv.catalog.AddonCatalogClient
import com.wihub.tv.data.AppRepository
import com.wihub.tv.data.WallpaperCatalog
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WatchProgressItem
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.player.PlayerActivity
import com.wihub.tv.ui.SearchActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogAndWatchTests {

    @Test
    fun parsesAddonCatalogAndMetaWithEpisodes() {
        val catalogJson = """
            {
              "metas": [
                {
                  "id": "tt0816692",
                  "type": "movie",
                  "name": "Interstellar",
                  "poster": "https://img/p.jpg",
                  "background": "https://img/bg.jpg",
                  "releaseInfo": "2014",
                  "imdbRating": "8.7",
                  "description": "A team of explorers...",
                  "genres": ["Sci-Fi", "Drama"]
                }
              ]
            }
        """.trimIndent()

        val items = AddonCatalogClient.parseCatalogJson(catalogJson, "movie")
        assertEquals(1, items.size)
        assertEquals("Interstellar", items[0].name)
        assertEquals("8.7", items[0].imdbRating)

        val metaJson = """
            {
              "meta": {
                "id": "tt0944947",
                "type": "series",
                "name": "Sample Series",
                "videos": [
                  {"id": "tt0944947:1:2", "season": 1, "episode": 2, "name": "Ep 2"},
                  {"id": "tt0944947:1:1", "season": 1, "episode": 1, "name": "Ep 1"}
                ]
              }
            }
        """.trimIndent()
        val details = AddonCatalogClient.parseMetaJson(metaJson, "series")
        assertNotNull(details)
        assertEquals(2, details!!.episodes.size)
        assertEquals(1, details.episodes[0].episode)
        assertEquals(2, details.episodes[1].episode)
    }

    @Test
    fun classifiesHttpDirectVsP2pStreams() {
        val streamsJson = """
            {
              "streams": [
                {"name": "Direct 1080p", "url": "https://cdn.example.com/video.m3u8"},
                {"name": "Torrent 4K", "infoHash": "abcdef1234567890"}
              ]
            }
        """.trimIndent()

        val parsed = AddonCatalogClient.parseStreamsJson(streamsJson, "MyAddon")
        assertEquals(2, parsed.size)
        assertTrue(parsed[0].isDirectHttp)
        assertFalse(parsed[1].isDirectHttp)
        assertEquals("abcdef1234567890", parsed[1].infoHash)
    }

    @Test
    fun prioritizesDirectHttpDubladoPtBrStreamsFromFenixFlix() {
        val streamsJson = """
            {
              "streams": [
                {"name": "Torrent 4K", "infoHash": "12345"},
                {"name": "FenixFlix 1080p", "title": "Matrix\nLegendado\nZeus", "url": "https://hub.fenixhub.online/r/sub"},
                {"name": "FenixFlix 1080p", "title": "Matrix\nDublado\nBadger", "url": "https://hub.fenixhub.online/r/dub"}
              ]
            }
        """.trimIndent()

        val parsed = AddonCatalogClient.parseStreamsJson(streamsJson, "FenixFlix")
        assertEquals(3, parsed.size)
        assertTrue(parsed[0].isDirectHttp)
        assertTrue(parsed[0].title.contains("Dublado"))
        assertEquals("https://hub.fenixhub.online/r/dub", parsed[0].directHttpUrl)
        assertTrue(parsed[1].isDirectHttp)
        assertTrue(parsed[1].title.contains("Legendado"))
        assertFalse(parsed[2].isDirectHttp)
    }

    @Test
    fun watchProgressCalculatesRemainingTimeAndCompletion() {
        val mid = WatchProgressItem(
            contentId = "tt1",
            mediaType = "movie",
            title = "Duna",
            subtitle = "2024",
            backdropUrl = "",
            streamUrl = "https://x/v.mp4",
            externalDeepLink = "",
            positionMs = 30 * 60_000L,
            durationMs = 132 * 60_000L,
            updatedAt = 1L
        )
        assertEquals(22, mid.progressPercent())
        assertEquals("1h 42min restantes", mid.remainingLabel())
        assertFalse(mid.isCompleted())

        val done = mid.copy(positionMs = 128 * 60_000L)
        assertTrue(done.isCompleted())
    }

    @Test
    fun extractsQualityAndAudioLabelCleanlyForLoadingScreen() {
        assertEquals(
            "1080p Full HD  •  Dublado PT-BR",
            PlayerActivity.extractQualityAndAudio("FenixFlix 1080p · Matrix · Dublado · Badger")
        )
        assertEquals(
            "4K Ultra HD  •  Legendado",
            PlayerActivity.extractQualityAndAudio("2160p HDR · Legendado · Zeus")
        )
        assertEquals(
            "720p HD  •  Dual Áudio",
            PlayerActivity.extractQualityAndAudio("720p Dual Audio")
        )
        assertEquals(
            "CAM (Cinema)  •  Dublado PT-BR",
            PlayerActivity.extractQualityAndAudio("FenixFlix CAM · Dublado")
        )
    }

    @Test
    fun detectsCamQualityAndPrioritizesPreferredAndHdStreams() {
        assertTrue(ResolvedStream.isCamLabel("FenixFlix HDCAM · Dublado"))
        assertTrue(ResolvedStream.isCamLabel("Filme 2026 [TS] Dublado"))
        assertFalse(ResolvedStream.isCamLabel("O Caminho de Casa 1080p Dublado"))

        val cam = ResolvedStream("Fenix", "HDCAM · Dublado", "https://a/cam.mp4", null)
        val leg = ResolvedStream("Fenix", "1080p · Legendado", "https://a/leg.mp4", null)
        val dub = ResolvedStream("Fenix", "1080p · Dublado", "https://a/dub.mp4", null)

        // Continue Watching prioritizes last-used stream URL at index 0 and keeps all candidates
        val resumed = ResolvedStream.prioritizeStreams(listOf(cam, dub, leg), preferredUrl = "https://a/leg.mp4")
        assertEquals(3, resumed.size)
        assertEquals("https://a/leg.mp4", resumed[0].directHttpUrl)
        assertEquals("https://a/dub.mp4", resumed[1].directHttpUrl)
        assertEquals("https://a/cam.mp4", resumed[2].directHttpUrl)

        // Audio profile switch puts Legendado first while keeping non-CAM ahead of CAM
        val byProfile = ResolvedStream.prioritizeStreams(
            listOf(cam, dub, leg),
            preferredProfile = StreamAudioProfile.LEGENDADO
        )
        assertEquals("https://a/leg.mp4", byProfile[0].directHttpUrl)
    }

    @Test
    fun parsesOpenSubtitlesPrioritizingPortugueseBr() {
        val json = """
            {
              "subtitles": [
                {"id": "1", "lang": "eng", "url": "https://subs/en.srt", "releaseFormat": "WEB"},
                {"id": "2", "lang": "pob", "url": "https://subs/ptbr.srt", "releaseFormat": "BluRay"},
                {"id": "3", "lang": "fre", "url": "https://subs/fr.srt"}
              ]
            }
        """.trimIndent()
        val subs = AddonCatalogClient.parseSubtitlesJson(json)
        assertEquals(2, subs.size)
        assertEquals("pob", subs[0].lang)
        assertTrue(subs[0].label.contains("Português (BR)"))
        assertEquals("eng", subs[1].lang)
    }

    @Test
    fun interleavesSourcesOneByOneAndDeduplicatesTaggedTitles() {
        fun m(id: String, name: String, rating: String = "", year: String = "2026") = MediaItemSummary(
            id = id, type = "movie", name = name, posterUrl = "https://p/$id",
            backgroundUrl = "", releaseInfo = year, imdbRating = rating, description = ""
        )
        val fenix = listOf(m("tt1", "Duna"), m("tt2", "Matrix"))
        val iracema = listOf(m("xt1", "Duna [L]"), m("xt2", "Avatar"), m("xt3", "Avatar [L]"))
        val mico = listOf(m("tt3", "Interestelar"), m("tt2", "Matrix (Dublado)"))

        val merged = CatalogAggregator.interleaveRoundRobin(listOf(fenix, iracema, mico), limit = 10)
        // Round 1: fenix[0]=Duna, iracema skips Duna[L] -> takes Avatar, mico[0]=Interestelar
        // Round 2: fenix[1]=Matrix, iracema skips Avatar[L], mico skips Matrix
        assertEquals(listOf("Duna", "Avatar", "Interestelar", "Matrix"), merged.map { it.name })
    }

    @Test
    fun sortsByImdbRatingAndBuildsYearReleasesWithPtEnrichment() {
        fun m(id: String, name: String, rating: String, year: String, desc: String = "") = MediaItemSummary(
            id = id, type = "movie", name = name, posterUrl = "https://p/$id",
            backgroundUrl = "", releaseInfo = year, imdbRating = rating, description = desc
        )
        val imdbYear = listOf(
            m("tt10", "The Odyssey", "8.4", "2026"),
            m("tt11", "Old Classic", "9.0", "2014"),
            m("tt12", "New Hit", "7.8", "2026")
        )
        val extra = listOf(
            m("tt13", "Top 2026", "8.9", "2026"),
            m("tt14", "Drama 2026", "7.2", "2026"),
            m("tt15", "Action 2026", "8.1", "2026"),
            m("tt16", "Comedy 2026", "6.9", "2026"),
            m("tt17", "SciFi 2026", "8.6", "2026"),
            m("tt18", "Thriller 2026", "7.5", "2026"),
            m("tt19", "NoRating 2026", "", "2026")
        )
        val ptIndex = mapOf(
            "tt10" to m("tt10", "A Odisseia", "", "2026", "Sinopse PT-BR")
        )

        val releases = CatalogAggregator.buildYearReleases(imdbYear, extra, ptIndex, targetYear = 2026, limit = 10)
        assertTrue(releases.all { it.releaseYearInt() == 2026 })
        assertEquals("Top 2026", releases[0].name)
        assertEquals("SciFi 2026", releases[1].name)
        assertEquals("A Odisseia", releases[2].name)
        assertEquals("Sinopse PT-BR", releases[2].description)
        assertEquals("8.4", releases[2].imdbRating)

        val sortedRecent = CatalogAggregator.sortItems(imdbYear, MediaSortMode.RECENT)
        assertEquals(2026, sortedRecent[0].releaseYearInt())
        val sortedImdb = CatalogAggregator.sortItems(imdbYear, MediaSortMode.IMDB_RATING)
        assertEquals("Old Classic", sortedImdb[0].name)
    }

    @Test
    fun mergePreferPortugueseOverridesEnglishImdbTitleAndSynopsis() {
        val englishImdb = MediaItemSummary(
            id = "tt33764258",
            type = "movie",
            name = "The Odyssey",
            posterUrl = "https://imdb/p.jpg",
            backgroundUrl = "https://imdb/bg.jpg",
            releaseInfo = "2026",
            imdbRating = "8.5",
            description = "Follows Odysseus on his journey home.",
            sourceManifestUrl = AddonCatalogClient.CINEMETA_MANIFEST
        )
        val ptFenix = MediaItemSummary(
            id = "tt33764258",
            type = "movie",
            name = "A Odisseia",
            posterUrl = "https://tmdb/pt.jpg",
            backgroundUrl = "https://tmdb/bg.jpg",
            releaseInfo = "2026",
            imdbRating = "",
            description = "Acompanhe o rei grego Odisseu em sua perigosa jornada.",
            sourceManifestUrl = AddonCatalogClient.FENIXFLIX_MANIFEST
        )

        val merged = CatalogCacheManager.mergePreferPortuguese(englishImdb, ptFenix)
        assertEquals("A Odisseia", merged.name)
        assertEquals("Acompanhe o rei grego Odisseu em sua perigosa jornada.", merged.description)
        assertEquals("8.5", merged.imdbRating)
        assertEquals(AddonCatalogClient.FENIXFLIX_MANIFEST, merged.sourceManifestUrl)
    }

    @Test
    fun resumePrioritizesFreshMatchingServerWhenOldTokenUrlExpired() {
        val freshZeus = ResolvedStream("FenixFlix", "FenixFlix 1080p · Dublado · Zeus", "https://hub/r/new_zeus", null)
        val freshBadger = ResolvedStream("FenixFlix", "FenixFlix 1080p · Dublado · Badger", "https://hub/r/new_badger", null)
        val freshLeg = ResolvedStream("FenixFlix", "FenixFlix 1080p · Legendado · Viper", "https://hub/r/new_viper", null)

        // Expired URL is NOT present in fresh list, but server label hint matches Badger
        val ranked = ResolvedStream.prioritizeStreams(
            streams = listOf(freshZeus, freshLeg, freshBadger),
            preferredUrl = "https://hub/r/expired_badger_old_token",
            preferredTitleHint = "FenixFlix 1080p · Dublado · Badger"
        )
        assertEquals(3, ranked.size)
        assertEquals("https://hub/r/new_badger", ranked[0].directHttpUrl)
    }

    @Test
    fun prioritizeStreamsKeeps4kAndDemotesBrokenSessionMirrors() {
        val crown4k = ResolvedStream("FenixFlix", "FenixFlix 4K · Dublado · Crown", "https://hub/r/crown4k", null)
        val farah4k = ResolvedStream("FenixFlix", "FenixFlix 4K · Dublado · Farah", "https://hub/r/farah4k", null)
        val zeus1080 = ResolvedStream("FenixFlix", "FenixFlix 1080p · Dublado · Zeus", "https://hub/r/zeus1080", null)

        val ranked = ResolvedStream.prioritizeStreams(
            streams = listOf(crown4k, farah4k, zeus1080),
            failedServerKeys = setOf("crown")
        )
        assertEquals("https://hub/r/farah4k", ranked[0].directHttpUrl)
        assertEquals("https://hub/r/zeus1080", ranked[1].directHttpUrl)
        assertEquals("https://hub/r/crown4k", ranked[2].directHttpUrl)
    }

    @Test
    fun hdmiCecVendorAndNameOverrideManualNotebookPortProfileForXbox() {
        val notebookOnHdmi1 = listOf(com.wihub.tv.data.HdmiPortProfile("hdmi_1", "Notebook", "notebook"))
        val byVendor = com.wihub.tv.data.SmartDeviceMonitor.classifyHdmiDevice(
            cecName = "",
            customLabel = "",
            portLabel = "HDMI 1",
            profiles = notebookOnHdmi1,
            cecVendorId = 0x0050F2
        )
        assertEquals(com.wihub.tv.data.SmartDeviceKind.XBOX, byVendor.second)
        assertEquals("Xbox", byVendor.first)
    }

    @Test
    fun searchHistoryDeduplicatesCaseInsensitivelyAndCapsSize() {
        val initial = listOf("Batman", "Avatar", "Duna")
        val updated = SearchActivity.SearchHistoryStore.mergeHistory(initial, "avatar", maxItems = 3)
        assertEquals(listOf("avatar", "Batman", "Duna"), updated)

        val capped = SearchActivity.SearchHistoryStore.mergeHistory(updated, "Matrix", maxItems = 3)
        assertEquals(listOf("Matrix", "avatar", "Batman"), capped)
    }

    @Test
    fun configPersistsAndClampsUiScalePercent() {
        val cfg = WiHubConfig(uiScalePercent = 120)
        val parsed = WiHubConfig.fromJson(cfg.toJson().toString())
        assertEquals(120, parsed.uiScalePercent)

        val tooHigh = WiHubConfig.fromJson("""{"uiScalePercent": 250}""")
        assertEquals(135, tooHigh.uiScalePercent)

        val tooLow = WiHubConfig.fromJson("""{"uiScalePercent": 40}""")
        assertEquals(80, tooLow.uiScalePercent)
    }

    @Test
    fun wallpaperCatalogIncludesAll19HighResDayAndNightWallpapers() {
        assertEquals(10, WallpaperCatalog.dayWallpapers.size)
        assertEquals(9, WallpaperCatalog.nightWallpapers.size)
        assertEquals(19, WallpaperCatalog.all.size)
        assertEquals(19, WallpaperCatalog.all.map { it.id }.toSet().size)
        assertEquals("day_lencois", WallpaperCatalog.resolve("day_lencois").id)
        assertEquals("night_spiral", WallpaperCatalog.resolve("night_spiral").id)
        assertTrue(WallpaperCatalog.resolve("auto", hourOfDay = 22).isNight)
        assertFalse(WallpaperCatalog.resolve("auto", hourOfDay = 11).isNight)
    }

    @Test
    fun configPersistsCustomAppOrderAndSortsInstalledApps() {
        val customOrder = listOf("com.example.video", "com.example.player", "com.example.music")
        val cfg = WiHubConfig(appOrder = customOrder)
        val parsed = WiHubConfig.fromJson(cfg.toJson().toString())
        assertEquals(customOrder, parsed.appOrder)

        val apps = listOf(
            "com.example.music" to "Music App",
            "com.other.app" to "Alpha",
            "com.example.player" to "Player App",
            "com.example.video" to "Video App"
        )
        val sorted = AppRepository.sortByOrder(
            items = apps,
            keySelector = { it.first },
            labelSelector = { it.second },
            customOrder = customOrder
        )
        assertEquals(
            listOf("com.example.video", "com.example.player", "com.example.music", "com.other.app"),
            sorted.map { it.first }
        )
    }

    @Test
    fun watchProgressTracksCompletedFlagAndConvertsToMediaSummary() {
        val completed = WatchProgressItem(
            contentId = "tt0816692",
            mediaType = "movie",
            title = "Interestelar",
            subtitle = "2014",
            backdropUrl = "https://img/bg.jpg",
            streamUrl = "https://stream/1",
            positionMs = 9_900_000L,
            durationMs = 10_000_000L,
            updatedAt = 123456L,
            completed = true
        )
        assertTrue(completed.isCompleted())
        assertEquals(100, completed.progressPercent())
        assertEquals("Assistido", completed.remainingLabel())
        assertEquals("tt0816692", completed.toMediaSummary().id)

        val epItem = completed.copy(contentId = "tt0903747:1:3", mediaType = "series", completed = false, positionMs = 1_000_000L)
        assertFalse(epItem.isCompleted())
        assertEquals("tt0903747", epItem.toMediaSummary().id)
    }

    @Test
    fun parseXboxSmartGlassDiscoveryResponseExtractsNameUuidAndLiveId() {
        // Construct a realistic 0xDD01 SmartGlass discovery response containing an X.509 DER CN Live ID
        val name = "XboxOne".toByteArray(Charsets.UTF_8)
        val uuid = "FFE1668D-45BA-4EF9-4287-B12EFF81452A".toByteArray(Charsets.UTF_8)
        val caCn = "XBL Smart Glass Issuing CA".toByteArray(Charsets.UTF_8)
        val liveCn = "FD00CB0762814019".toByteArray(Charsets.UTF_8)
        val certDer = java.io.ByteArrayOutputStream().apply {
            write(byteArrayOf(0x30, 0x40, 0x06, 0x03, 0x55, 0x04, 0x03, 0x13, caCn.size.toByte()))
            write(caCn)
            write(byteArrayOf(0x30, 0x20, 0x06, 0x03, 0x55, 0x04, 0x03, 0x13, liveCn.size.toByte()))
            write(liveCn)
        }.toByteArray()

        val payload = java.io.ByteArrayOutputStream().apply {
            // flags (4) + deviceType (2)
            write(byteArrayOf(0x00, 0x00, 0x00, 0x06, 0x00, 0x01))
            // nameLen (2) + name + NUL
            write(byteArrayOf(0x00, name.size.toByte()))
            write(name)
            write(0x00)
            // uuidLen (2) + uuid + NUL
            write(byteArrayOf(0x00, uuid.size.toByte()))
            write(uuid)
            write(0x00)
            // lastError (4) + certLen (2) + certDer
            write(byteArrayOf(0x00, 0x00, 0x00, 0x00))
            write(byteArrayOf(((certDer.size ushr 8) and 0xFF).toByte(), (certDer.size and 0xFF).toByte()))
            write(certDer)
        }.toByteArray()

        val packet = java.io.ByteArrayOutputStream().apply {
            write(byteArrayOf(0xDD.toByte(), 0x01))
            write(byteArrayOf(((payload.size ushr 8) and 0xFF).toByte(), (payload.size and 0xFF).toByte()))
            write(byteArrayOf(0x00, 0x02))
            write(payload)
        }.toByteArray()

        val parsed = com.wihub.tv.data.LanConsoleDiscovery.parseXboxDiscoveryResponse(
            data = packet,
            length = packet.size,
            ipAddress = "192.168.100.168"
        )
        assertNotNull(parsed)
        assertEquals("Xbox One", parsed!!.name)
        assertEquals("FFE1668D-45BA-4EF9-4287-B12EFF81452A", parsed.consoleId)
        assertEquals("FD00CB0762814019", parsed.liveId)
        assertEquals("192.168.100.168", parsed.ipAddress)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.XBOX, parsed.kind)
        assertTrue(parsed.isOnline)
    }

    @Test
    fun buildXboxPowerOnPacketMatchesSmartGlassSpec() {
        val pkt = com.wihub.tv.data.LanConsoleDiscovery.buildXboxPowerOnPacket("fd00cb0762814019")
        // 6-byte header + 2-byte liveId len + 16-byte ASCII + 1 NUL = 25 bytes
        assertEquals(25, pkt.size)
        assertEquals(0xDD.toByte(), pkt[0])
        assertEquals(0x02.toByte(), pkt[1])
        assertEquals(0x00.toByte(), pkt[2])
        assertEquals(0x13.toByte(), pkt[3]) // payloadLen = 19
        assertEquals(0x00.toByte(), pkt[4])
        assertEquals(0x00.toByte(), pkt[5])
        assertEquals(0x00.toByte(), pkt[6])
        assertEquals(0x10.toByte(), pkt[7]) // liveIdLen = 16
        assertEquals("FD00CB0762814019", String(pkt, 8, 16, Charsets.US_ASCII))
        assertEquals(0x00.toByte(), pkt[24])
    }

    @Test
    fun parsePlayStationDiscoveryDetectsOnlineAndStandby() {
        val onlineResp = """
            HTTP/1.1 200 Ok
            host-id:AABBCCDDEEFF
            host-type:PS5
            host-name:PS5-Sala
        """.trimIndent()
        val psOnline = com.wihub.tv.data.LanConsoleDiscovery.parsePlayStationDiscoveryResponse(onlineResp, "192.168.1.50")
        assertNotNull(psOnline)
        assertEquals("PS5-Sala", psOnline!!.name)
        assertTrue(psOnline.isOnline)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.PLAYSTATION, psOnline.kind)

        val standbyResp = """
            HTTP/1.1 620 Server Standby
            host-id:AABBCCDDEEFF
            host-type:PS5
            host-name:PS5-Sala
        """.trimIndent()
        val psStandby = com.wihub.tv.data.LanConsoleDiscovery.parsePlayStationDiscoveryResponse(standbyResp, "192.168.1.50")
        assertNotNull(psStandby)
        assertFalse(psStandby!!.isOnline)
    }

    @Test
    fun autoBindAssociatesXboxWithActiveHdmiAndFallsBackToNotebookWhenXboxOff() {
        val hdmi1On = com.wihub.tv.data.PhysicalHdmiPort(
            inputId = "hw1",
            targetInputId = "hw1",
            portKey = "hdmi_1",
            baseLabel = "HDMI 1",
            isConnected = true,
            connectedAtMs = 100_000L,
            cecName = "",
            customLabel = "",
            cecVendorId = 0
        )
        val notebookProfile = listOf(com.wihub.tv.data.HdmiPortProfile("hdmi_1", "Notebook", "notebook"))
        val xboxOnline = com.wihub.tv.data.DiscoveredLanConsole(
            consoleId = "xbox-uuid-1",
            kind = com.wihub.tv.data.SmartDeviceKind.XBOX,
            name = "Xbox One",
            liveId = "FD00CB0762814019",
            ipAddress = "192.168.100.168",
            isOnline = true
        )

        // Scenario A: Xbox One is ON and plugged into HDMI 1 (overrides old static Notebook profile!)
        val resOnline = com.wihub.tv.data.SmartDeviceMonitor.correlateAndBuildDockItems(
            physicalPorts = listOf(hdmi1On),
            lanConsoles = listOf(xboxOnline),
            knownConsoles = emptyList(),
            profiles = notebookProfile,
            nowMs = 105_000L
        )
        assertEquals(1, resOnline.items.size)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.XBOX, resOnline.items[0].kind)
        assertEquals("Xbox One", resOnline.items[0].title)
        assertFalse(resOnline.items[0].isStandby)
        assertEquals("hdmi_1", resOnline.updatedKnownConsoles[0].boundPortKey)

        // Scenario B: Xbox One just powered off, UDP 5050 stopped, HDMI 1 stays hot for ~1-2 min
        // -> MUST NOT show a duplicate HDMI 1 / Notebook card beside Xbox One!
        val resShuttingDown = com.wihub.tv.data.SmartDeviceMonitor.correlateAndBuildDockItems(
            physicalPorts = listOf(hdmi1On),
            lanConsoles = emptyList(),
            knownConsoles = resOnline.updatedKnownConsoles,
            profiles = notebookProfile,
            isLanScan = true,
            nowMs = 200_000L
        )
        assertEquals(1, resShuttingDown.items.size)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.XBOX, resShuttingDown.items[0].kind)
        assertTrue(resShuttingDown.items[0].isStandby)
        assertEquals("Toque para ligar", resShuttingDown.items[0].subtitle)

        // Scenario C: Cold boot local scan (before LAN probe completes) while HDMI 1 is hot
        // -> MUST show ONLY ONE Xbox One card (never flash duplicate HDMI 1 + Xbox One!)
        val resColdBoot = com.wihub.tv.data.SmartDeviceMonitor.correlateAndBuildDockItems(
            physicalPorts = listOf(hdmi1On),
            lanConsoles = emptyList(),
            knownConsoles = resOnline.updatedKnownConsoles,
            profiles = notebookProfile,
            isLanScan = false,
            nowMs = 205_000L
        )
        assertEquals(1, resColdBoot.items.size)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.XBOX, resColdBoot.items[0].kind)
        assertFalse(resColdBoot.items[0].isStandby)

        // Scenario D: User physically unplugged Xbox and plugged Notebook into HDMI 1 (new connect timestamp > lastSeenAt)
        val hdmi1Replugged = hdmi1On.copy(connectedAtMs = 210_000L)
        val resNotebookAndStandby = com.wihub.tv.data.SmartDeviceMonitor.correlateAndBuildDockItems(
            physicalPorts = listOf(hdmi1Replugged),
            lanConsoles = emptyList(),
            knownConsoles = resOnline.updatedKnownConsoles,
            profiles = notebookProfile,
            isLanScan = true,
            nowMs = 215_000L
        )
        assertEquals(2, resNotebookAndStandby.items.size)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.NOTEBOOK, resNotebookAndStandby.items[0].kind)
        assertFalse(resNotebookAndStandby.items[0].isStandby)
        assertEquals(com.wihub.tv.data.SmartDeviceKind.XBOX, resNotebookAndStandby.items[1].kind)
        assertTrue(resNotebookAndStandby.items[1].isStandby)
        assertEquals("Toque para ligar", resNotebookAndStandby.items[1].subtitle)
    }

    @Test
    fun knownConsolesRoundTripInWiHubConfig() {
        val kc = com.wihub.tv.data.KnownLanConsole(
            consoleId = "FFE1668D-45BA-4EF9-4287-B12EFF81452A",
            kind = "xbox",
            name = "Xbox One",
            liveId = "FD00CB0762814019",
            lastIp = "192.168.100.168",
            boundPortKey = "hdmi_1",
            lastSeenAt = 1796170000000L
        )
        val cfg = WiHubConfig(knownConsoles = listOf(kc))
        val parsed = WiHubConfig.fromJson(cfg.toJson().toString())
        assertEquals(1, parsed.knownConsoles.size)
        assertEquals(kc, parsed.knownConsoles[0])
    }

    @Test
    fun parseImdbPrimaryVideosSelectsOfficialTrailer720pPreviewAnd1080pFull() {
        val sampleJson = """
            {
              "data": {
                "title": {
                  "primaryVideos": {
                    "edges": [
                      {
                        "node": {
                          "id": "vi1",
                          "name": { "value": "Cast Interview" },
                          "contentType": { "id": "amzn1.imdb.video.contenttype.interview", "displayName": { "value": "Interview" } },
                          "runtime": { "value": 180 },
                          "playbackURLs": [
                            { "url": "https://imdb-video.media-imdb.com/vi1/1080.mp4?Expires=1899999999", "videoMimeType": "MP4", "videoDefinition": "DEF_1080p" }
                          ]
                        }
                      },
                      {
                        "node": {
                          "id": "vi2",
                          "name": { "value": "Official Trailer" },
                          "contentType": { "id": "amzn1.imdb.video.contenttype.trailer", "displayName": { "value": "Trailer" } },
                          "runtime": { "value": 148 },
                          "playbackURLs": [
                            { "url": "https://imdb-video.media-imdb.com/vi2/1080.mp4?Expires=1899999999", "videoMimeType": "MP4", "videoDefinition": "DEF_1080p" },
                            { "url": "https://imdb-video.media-imdb.com/vi2/720.mp4?Expires=1899999999", "videoMimeType": "MP4", "videoDefinition": "DEF_720p" },
                            { "url": "https://imdb-video.media-imdb.com/vi2/master.m3u8?Expires=1899999999", "videoMimeType": "M3U8", "videoDefinition": "DEF_AUTO" }
                          ]
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val trailer = com.wihub.tv.catalog.TrailerRepository.parseImdbPrimaryVideosJson(
            jsonText = sampleJson,
            imdbId = "tt0816692",
            nowMs = 1_700_000_000_000L
        )
        assertNotNull(trailer)
        assertEquals("Official Trailer", trailer!!.title)
        assertTrue(trailer.previewUrl.contains("720.mp4"))
        assertTrue(trailer.fullUrl.contains("1080.mp4"))
        assertEquals(148, trailer.durationSec)
    }

    @Test
    fun scoreDubbedTrailerCandidateRequiresStrictTitleAndDubMatch() {
        val validDexter = com.wihub.tv.catalog.TrailerRepository.scoreDubbedTrailerCandidate(
            mediaTitle = "Dexter: Ressurreição",
            releaseYear = 2025,
            videoTitle = "Dexter: Ressurreição Temporada 1 | Trailer Official (2025) | Dublado | Paramount+",
            durationSec = 41
        )
        assertTrue(validDexter > 0)

        // Wrong movie missing franchise prefix "Dexter" MUST be rejected!
        val wrongMovie = com.wihub.tv.catalog.TrailerRepository.scoreDubbedTrailerCandidate(
            mediaTitle = "Dexter: Ressurreição",
            releaseYear = 2025,
            videoTitle = "Ressurreição - Trailer Dublado",
            durationSec = 149
        )
        assertTrue(wrongMovie < 0)

        // Mismatched year MUST be rejected!
        val oldYear = com.wihub.tv.catalog.TrailerRepository.scoreDubbedTrailerCandidate(
            mediaTitle = "A Odisseia",
            releaseYear = 2026,
            videoTitle = "A Odisseia (2016) Trailer Dublado",
            durationSec = 120
        )
        assertTrue(oldYear < 0)
    }

    @Test
    fun edgeAwareCardExpansionOpensRightAtLeftEdgeAndLeftAtRightEdge() {
        // First card pinned at left padding (14): MUST shift 0 so it opens purely to the RIGHT
        val shiftFirst = com.wihub.tv.ui.InlineTrailerController.computeExpansionScrollShift(
            cardLeft = 14,
            startWidth = 140,
            targetWidth = 344,
            rvPaddingLeft = 14,
            rvVisibleRight = 1150
        )
        assertEquals(0, shiftFirst)

        // Card near right edge (980 + 344 > 1150): MUST shift +174 so it opens to the LEFT without clipping
        val shiftRight = com.wihub.tv.ui.InlineTrailerController.computeExpansionScrollShift(
            cardLeft = 980,
            startWidth = 140,
            targetWidth = 344,
            rvPaddingLeft = 14,
            rvVisibleRight = 1150
        )
        assertEquals(174, shiftRight)

        // Middle card (450): MUST shift half of extraWidth (102) to push both left and right symmetrically
        val shiftMid = com.wihub.tv.ui.InlineTrailerController.computeExpansionScrollShift(
            cardLeft = 450,
            startWidth = 140,
            targetWidth = 344,
            rvPaddingLeft = 14,
            rvVisibleRight = 1150
        )
        assertEquals(102, shiftMid)
    }

    @Test
    fun trailerCacheNormalizesVolatileSignedQueryParameters() {
        val urlA = "https://cdn.example.com/videos/trailer.mp4?v=2&token=abc123&expires=1900000&x-amz-signature=xyz#t=10"
        val urlB = "https://cdn.example.com/videos/trailer.mp4?expires=2000000&sig=other&v=2"
        val normA = com.wihub.tv.player.TrailerCache.normalizeCacheKey(urlA)
        val normB = com.wihub.tv.player.TrailerCache.normalizeCacheKey(urlB)
        assertEquals("https://cdn.example.com/videos/trailer.mp4?v=2", normA)
        assertEquals(normA, normB)

        val onlyVolatile = com.wihub.tv.player.TrailerCache.normalizeCacheKey(
            "https://cdn.example.com/hls/master.m3u8?auth=1&hmac=2&exp=3#frag"
        )
        assertEquals("https://cdn.example.com/hls/master.m3u8", onlyVolatile)
    }

    @Test
    fun imageUrlOptimizerDownscalesOversizedPostersAndBackdrops() {
        assertEquals(
            "https://image.tmdb.org/t/p/w342/abc.jpg",
            com.wihub.tv.ui.ImageUrlOptimizer.optimizePosterUrl("https://image.tmdb.org/t/p/original/abc.jpg")
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w342/abc.jpg",
            com.wihub.tv.ui.ImageUrlOptimizer.optimizePosterUrl("https://image.tmdb.org/t/p/w780/abc.jpg")
        )
        assertEquals(
            "https://images.metahub.space/poster/medium/tt0816692/img",
            com.wihub.tv.ui.ImageUrlOptimizer.optimizePosterUrl("https://images.metahub.space/poster/large/tt0816692/img")
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/bg.jpg",
            com.wihub.tv.ui.ImageUrlOptimizer.optimizeBackdropUrl("https://image.tmdb.org/t/p/original/bg.jpg")
        )
        assertEquals(
            "https://images.metahub.space/background/medium/tt0816692/img",
            com.wihub.tv.ui.ImageUrlOptimizer.optimizeBackdropUrl("https://images.metahub.space/background/large/tt0816692/img")
        )
        assertEquals(210 to 315, com.wihub.tv.ui.ImageUrlOptimizer.dpSizePx(1.5f, 140, 210, 400, 600))
    }

    @Test
    fun trailerRaceCancelsImdbOnDubHitAndFallsBackWithoutExtraWait() = kotlinx.coroutines.runBlocking {
        val dubTrailer = com.wihub.tv.catalog.ResolvedTrailer(
            imdbId = "tt0816692",
            title = "Interestelar (Dublado)",
            previewUrl = "https://cdn.example.com/dub.m3u8",
            fullUrl = "https://cdn.example.com/dub.m3u8",
            isDubbedPtBr = true
        )
        var imdbFinished = false
        val startMs = System.currentTimeMillis()
        val (resolvedId, chosenDub) = com.wihub.tv.catalog.TrailerRepository.resolveTrailerRace(
            dubLookup = { dubTrailer },
            imdbLookup = {
                kotlinx.coroutines.delay(5_000L)
                imdbFinished = true
                "tt0816692" to null
            }
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals("tt0816692", resolvedId)
        assertEquals(dubTrailer, chosenDub)
        assertFalse(imdbFinished)
        assertTrue(elapsedMs < 1_000L)

        val imdbFallback = com.wihub.tv.catalog.ResolvedTrailer(
            imdbId = "tt0816692",
            title = "Official Trailer",
            previewUrl = "https://imdb-video.media-imdb.com/720.mp4",
            fullUrl = "https://imdb-video.media-imdb.com/1080.mp4",
            isDubbedPtBr = false
        )
        val (fallbackId, chosenImdb) = com.wihub.tv.catalog.TrailerRepository.resolveTrailerRace(
            dubLookup = { null },
            imdbLookup = { "tt0816692" to imdbFallback }
        )
        assertEquals("tt0816692", fallbackId)
        assertEquals(imdbFallback, chosenImdb)
    }

    @Test
    fun zeroRelayoutCardAnimationFrameComputesClipsAndNeighborShifts() {
        val collapsedLeftEdge = com.wihub.tv.ui.InlineTrailerController.computeCardAnimationFrame(
            progress = 0f,
            startWidth = 140,
            targetWidth = 344,
            actualLeftShift = 0
        )
        assertEquals(0, collapsedLeftEdge.clipLeft)
        assertEquals(140, collapsedLeftEdge.clipRight)
        assertEquals(0f, collapsedLeftEdge.leftNeighborTranslationX, 0.01f)
        assertEquals(-204f, collapsedLeftEdge.rightNeighborTranslationX, 0.01f)

        val midSym = com.wihub.tv.ui.InlineTrailerController.computeCardAnimationFrame(
            progress = 0.5f,
            startWidth = 140,
            targetWidth = 344,
            actualLeftShift = 102
        )
        assertEquals(51, midSym.clipLeft)
        assertEquals(293, midSym.clipRight)
        assertEquals(51f, midSym.leftNeighborTranslationX, 0.01f)
        assertEquals(-51f, midSym.rightNeighborTranslationX, 0.01f)

        val expanded = com.wihub.tv.ui.InlineTrailerController.computeCardAnimationFrame(
            progress = 1f,
            startWidth = 140,
            targetWidth = 344,
            actualLeftShift = 102
        )
        assertEquals(0, expanded.clipLeft)
        assertEquals(344, expanded.clipRight)
        assertEquals(0f, expanded.leftNeighborTranslationX, 0.01f)
        assertEquals(0f, expanded.rightNeighborTranslationX, 0.01f)
    }

    @Test
    fun catalogCacheManagerNegativeCacheRespectsTtlAndClearedByPut() {
        val testId = "tt9990001"
        val baseNow = 1_000_000L
        CatalogCacheManager.markNegativeMeta("movie", testId, nowMs = baseNow)
        assertTrue(CatalogCacheManager.isNegativelyCached("movie", testId, nowMs = baseNow + 60_000L))
        assertFalse(CatalogCacheManager.isNegativelyCached("movie", testId, nowMs = baseNow + 31L * 60_000L))

        CatalogCacheManager.markNegativeMeta("movie", testId, nowMs = baseNow)
        val item = MediaItemSummary(
            id = testId,
            type = "movie",
            name = "Filme Cache Unit",
            posterUrl = "https://img/p.jpg",
            backgroundUrl = "https://img/bg.jpg",
            releaseInfo = "2024",
            imdbRating = "8.1",
            description = "Teste unitário LRU"
        )
        CatalogCacheManager.putCachedMeta(item)
        assertFalse(CatalogCacheManager.isNegativelyCached("movie", testId, nowMs = baseNow + 1_000L))
        assertEquals("Filme Cache Unit", CatalogCacheManager.getCachedMeta("movie", testId)?.name)
    }

    @Test
    fun dailymotionMasterPlaylistExtractsDirectCdnVariantsAndCacheNormalizesSec2() {
        val sampleMaster = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=836280,CODECS="mp4a.40.2,avc1.64001f",RESOLUTION=848x360,NAME="480"
            https://vod3.cf.dmcdn.net/sec2(TOKEN_480)/video/846/003/498300648_mp4_h264_aac_hq.m3u8#cell=cf3
            #EXT-X-STREAM-INF:BANDWIDTH=460560,CODECS="mp4a.40.2,avc1.42001e",RESOLUTION=512x216,NAME="380"
            https://vod3.cf.dmcdn.net/sec2(TOKEN_380)/video/846/003/498300648_mp4_h264_aac.m3u8#cell=cf3
            #EXT-X-STREAM-INF:BANDWIDTH=2149280,CODECS="mp4a.40.2,avc1.64001f",RESOLUTION=1280x544,NAME="720"
            https://vod3.cf.dmcdn.net/sec2(TOKEN_720)/video/846/003/498300648_mp4_h264_aac_hd.m3u8#cell=cf3
        """.trimIndent()

        val variants = com.wihub.tv.catalog.TrailerRepository.parseDailymotionMasterPlaylist(sampleMaster)
        assertNotNull(variants)
        assertEquals(
            "https://vod3.cf.dmcdn.net/sec2(TOKEN_480)/video/846/003/498300648_mp4_h264_aac_hq.m3u8",
            variants!!.first
        )
        assertEquals(
            "https://vod3.cf.dmcdn.net/sec2(TOKEN_720)/video/846/003/498300648_mp4_h264_aac_hd.m3u8",
            variants.second
        )

        val segA = "https://vod3.cf.dmcdn.net/sec2(AAA111)/frag(1)/video/846/003/498300648_mp4_h264_aac_hq.ts#cell=cf3"
        val segB = "https://vod3.cf.dmcdn.net/sec2(BBB222)/frag(1)/video/846/003/498300648_mp4_h264_aac_hq.ts"
        assertEquals(
            "https://vod3.cf.dmcdn.net/sec2/frag(1)/video/846/003/498300648_mp4_h264_aac_hq.ts",
            com.wihub.tv.player.TrailerCache.normalizeCacheKey(segA)
        )
        assertEquals(
            com.wihub.tv.player.TrailerCache.normalizeCacheKey(segA),
            com.wihub.tv.player.TrailerCache.normalizeCacheKey(segB)
        )
    }

    @Test
    fun watchProgressMigrationV9RebuildsLegacyV7AndBrokenV8SchemasAndSkipsCleanV9() {
        assertEquals(10, WatchProgressDatabase.DB_VERSION)
        assertEquals(60_000L, WatchProgressDatabase.MIN_CONTINUE_POSITION_MS)

        // 1) Legacy v7 schema: has NOT NULL stremio_deep_link, no external_deep_link
        val v7Cols = setOf(
            "content_id", "media_type", "title", "subtitle", "backdrop_url", "stream_url",
            "stremio_deep_link", "position_ms", "duration_ms", "updated_at",
            "logo_url", "stream_label", "completed", "hidden_from_continue", "source_manifest_url"
        )
        assertTrue(WatchProgressDatabase.needsLegacyDeepLinkRebuild(v7Cols))
        val v7Statements = WatchProgressDatabase.buildLegacyDeepLinkMigrationSqlStatements(v7Cols)
        assertEquals(5, v7Statements.size)
        assertTrue(v7Statements[1].contains("CREATE TABLE watch_progress_new"))
        assertFalse(v7Statements[1].contains("stremio_deep_link"))
        assertTrue(v7Statements[1].contains("external_deep_link TEXT NOT NULL DEFAULT ''"))
        assertTrue(v7Statements[2].contains("INSERT OR REPLACE INTO watch_progress_new"))
        assertTrue(v7Statements[2].contains("COALESCE(stremio_deep_link, '')"))
        assertEquals("DROP TABLE watch_progress", v7Statements[3])
        assertEquals("ALTER TABLE watch_progress_new RENAME TO watch_progress", v7Statements[4])

        // 2) Broken v8 schema (upgraded from v7): has BOTH stremio_deep_link AND external_deep_link
        val brokenV8Cols = v7Cols + "external_deep_link"
        assertTrue(WatchProgressDatabase.needsLegacyDeepLinkRebuild(brokenV8Cols))
        val v8Statements = WatchProgressDatabase.buildLegacyDeepLinkMigrationSqlStatements(brokenV8Cols)
        assertEquals(5, v8Statements.size)
        assertFalse(v8Statements[1].contains("stremio_deep_link"))
        assertTrue(v8Statements[2].contains("COALESCE(NULLIF(external_deep_link, ''), stremio_deep_link, '')"))

        // 3) Clean fresh v8/v9 schema: no stremio_deep_link -> no rebuild needed
        val cleanCols = brokenV8Cols - "stremio_deep_link"
        assertFalse(WatchProgressDatabase.needsLegacyDeepLinkRebuild(cleanCols))
        assertTrue(WatchProgressDatabase.buildLegacyDeepLinkMigrationSqlStatements(cleanCols).isEmpty())

        // 4) Continue Watching query filters by >= 60s WITHOUT requiring >= 3% on long movies and excludes soft-deleted rows
        val recentWhere = WatchProgressDatabase.buildRecentContinueWhereClause(12)
        assertTrue(recentWhere.contains("deleted_at = 0"))
        assertTrue(recentWhere.contains("position_ms >= 60000"))
        assertFalse(recentWhere.contains("position_ms * 100"))
    }

    @Test
    fun watchProgressUpsertGuardBlocksSideEffectsOnFailedRowIdAndUpdatesStateFlowOnSuccess() {
        val versionBefore = WatchProgressDatabase.dataVersion.get()
        var removedFromWatchLater = false

        val failedOk = WatchProgressDatabase.handleUpsertRowId(-1L, "tt0816692") {
            removedFromWatchLater = true
            WatchProgressDatabase.bumpDataVersion()
        }
        assertFalse(failedOk)
        assertFalse(removedFromWatchLater)
        assertEquals(versionBefore, WatchProgressDatabase.dataVersion.get())

        val succeededOk = WatchProgressDatabase.handleUpsertRowId(42L, "tt0816692") {
            removedFromWatchLater = true
            WatchProgressDatabase.bumpDataVersion()
        }
        assertTrue(succeededOk)
        assertTrue(removedFromWatchLater)
        assertEquals(versionBefore + 1L, WatchProgressDatabase.dataVersion.get())
        assertEquals(WatchProgressDatabase.dataVersion.get(), WatchProgressDatabase.dataVersionFlow.value)
    }

    @Test
    fun watchProgressItemIsCompletedFollowsMovieAndSeriesCreditsPolicy() {
        // Long movie (120 min): 92% (110.4 min) marks completed even before 95%
        val longMovie = WatchProgressItem(
            contentId = "tt100",
            mediaType = "movie",
            title = "Filme Longo",
            subtitle = "2025",
            backdropUrl = "",
            streamUrl = "https://x/m.mp4",
            positionMs = 111L * 60_000L,
            durationMs = 120L * 60_000L,
            updatedAt = 1L
        )
        assertTrue(longMovie.isCompleted())
        assertFalse(longMovie.copy(positionMs = 100L * 60_000L).isCompleted())

        // Long series episode (45 min): remaining 55s -> completed; remaining 2m -> not completed
        val longEp = WatchProgressItem(
            contentId = "tt200:1:1",
            mediaType = "series",
            title = "Série",
            subtitle = "T1 E1",
            backdropUrl = "",
            streamUrl = "https://x/e.mp4",
            positionMs = 45L * 60_000L - 55_000L,
            durationMs = 45L * 60_000L,
            updatedAt = 1L
        )
        assertTrue(longEp.isCompleted())
        assertFalse(longEp.copy(positionMs = 42L * 60_000L).isCompleted())
    }

    @Test
    fun seriesCompletionHelperRequiresAllReleasedEpisodesWatched() {
        val released = listOf("tt900:1:1", "tt900:1:2", "tt900:1:3")
        assertFalse(WatchProgressDatabase.isSeriesCompletedFromEpisodes(released, setOf("tt900:1:1", "tt900:1:2")))
        assertTrue(WatchProgressDatabase.isSeriesCompletedFromEpisodes(released, setOf("tt900:1:1", "tt900:1:2", "tt900:1:3")))
        assertFalse(WatchProgressDatabase.isSeriesCompletedFromEpisodes(emptyList(), setOf("tt900:1:1")))
    }

    @Test
    fun cloudSyncMergePreservesDeviceLocalFieldsAndAppliesAccountAndDeviceWallpaper() {
        val local = WiHubConfig(
            cityName = "São Paulo",
            latitude = -23.5505,
            longitude = -46.6333,
            showWeather = true,
            autoLocation = false,
            wallpaperId = "day_leaf",
            uiScalePercent = 115,
            userHiddenApps = listOf("com.netflix.ninja"),
            appOrder = listOf("com.google.android.youtube.tv", "com.spotify.tv.android"),
            knownConsoles = listOf(
                com.wihub.tv.data.KnownLanConsole(consoleId = "xbox-1", kind = "xbox", name = "Xbox")
            )
        )
        val remote = com.wihub.tv.billing.RemoteAccountConfig(
            showWeather = false,
            weatherCity = "Curitiba",
            weatherLat = -25.4284,
            weatherLon = -49.2733,
            weatherAuto = false,
            wallpaperMode = "fixed",
            wallpaperId = "night_ginkgo",
            playlists = listOf(
                com.wihub.tv.billing.RemotePlaylistEntry("Casa", "https://iptv.example.com/a.m3u", "https://iptv.example.com/a.xml")
            ),
            addons = listOf(
                com.wihub.tv.billing.RemoteAddonEntry("Extra", "https://addon.example.com/manifest.json", true)
            )
        )
        val deviceWall = com.wihub.tv.billing.RemoteDeviceWallpaperMeta(
            mode = "custom",
            wallpaperId = "custom",
            pendingTransferId = null,
            hasPendingImage = false
        )

        val merged = com.wihub.tv.data.CloudSyncManager.mergeCloudConfigIntoLocal(
            local = local,
            remote = remote,
            deviceWall = deviceWall,
            hasLocalCustomFile = true
        )

        // Account fields applied
        assertFalse(merged.config.showWeather)
        assertEquals("Curitiba", merged.config.cityName)
        assertEquals(-25.4284, merged.config.latitude, 0.0001)
        assertEquals("custom", merged.config.wallpaperId)
        assertTrue(merged.playlistsChanged)
        assertTrue(merged.addonsChanged)
        assertEquals("https://iptv.example.com/a.m3u", merged.config.playlists.first().m3uUrl)
        assertEquals("https://addon.example.com/manifest.json", merged.config.addons.first().manifestUrl)

        // Device-local fields MUST remain untouched
        assertEquals(115, merged.config.uiScalePercent)
        assertEquals(listOf("com.netflix.ninja"), merged.config.userHiddenApps)
        assertEquals(listOf("com.google.android.youtube.tv", "com.spotify.tv.android"), merged.config.appOrder)
        assertEquals(1, merged.config.knownConsoles.size)
    }

    @Test
    fun accountClientParsesRemoteConfigAndMediaSyncResponsesCleanly() {
        val cfgJson = """
            {
              "config": {
                "showWeather": true,
                "weatherCity": "Florianópolis",
                "weatherLat": -27.5954,
                "weatherLon": -48.5480,
                "weatherAuto": false,
                "wallpaperMode": "fixed",
                "wallpaperId": "night_coast",
                "playlists": [{"name": "Sala", "m3uUrl": "https://x/a.m3u", "epgUrl": "https://x/e.xml"}],
                "addons": [{"name": "A1", "manifestUrl": "https://x/manifest.json", "enabled": true}]
              },
              "deviceWallpaper": {
                "mode": "custom",
                "wallpaperId": "custom",
                "pendingTransferId": "11111111-2222-3333-4444-555555555555",
                "hasPendingImage": true
              }
            }
        """.trimIndent()
        val parsedCfg = com.wihub.tv.billing.WiHubAccountClient.parseRemoteConfigResponse(cfgJson)
        assertNotNull(parsedCfg)
        assertEquals("Florianópolis", parsedCfg!!.config!!.weatherCity)
        assertEquals(1, parsedCfg.config!!.playlists.size)
        assertEquals("11111111-2222-3333-4444-555555555555", parsedCfg.deviceWallpaper!!.pendingTransferId)

        val mediaJson = """
            {
              "ok": true,
              "serverTimeMs": 1797440210000,
              "watchProgress": [
                {
                  "contentId": "tt0816692",
                  "mediaType": "movie",
                  "title": "Interestelar",
                  "completed": true,
                  "positionMs": 1000,
                  "durationMs": 1000,
                  "updatedAtMs": 1797440200000,
                  "deletedAtMs": 0
                }
              ],
              "libraryItems": [
                {
                  "listType": "favorite",
                  "contentId": "tt0816692",
                  "mediaType": "movie",
                  "name": "Interestelar",
                  "addedAtMs": 1797440100000,
                  "updatedAtMs": 1797440100000,
                  "deletedAtMs": 0
                }
              ]
            }
        """.trimIndent()
        val parsedMedia = com.wihub.tv.billing.WiHubAccountClient.parseMediaSyncResponse(mediaJson)
        assertNotNull(parsedMedia)
        assertEquals(1797440210000L, parsedMedia!!.serverTimeMs)
        assertEquals(1, parsedMedia.watchProgress.size)
        assertTrue(parsedMedia.watchProgress[0].completed)
        assertEquals(1, parsedMedia.libraryItems.size)
        assertEquals("favorite", parsedMedia.libraryItems[0].listType)
    }
}
