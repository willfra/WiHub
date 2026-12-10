package com.wihub.tv

import com.wihub.tv.iptv.ChannelDeduplicator
import com.wihub.tv.iptv.EpgProgram
import com.wihub.tv.iptv.LiveChannel
import com.wihub.tv.iptv.M3uParser
import com.wihub.tv.iptv.XmltvEpgParser
import com.wihub.tv.ui.EpgTimeWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class IptvParsersTest {

    @Test
    fun m3uParserExtractsMetadataAndDeduplicatesUrls() {
        val sample = """
            #EXTM3U
            #EXTINF:-1 tvg-id="SBTNacional.br" tvg-logo="https://img/sbt.png" group-title="Brazil;News",SBT HD
            https://stream.example.com/sbt.m3u8
            #EXTINF:-1 tvg-id="PlutoCine" tvg-logo="https://img/cine.png" group-title="Filmes",Pluto TV Cine Sucessos
            https://stream.example.com/pluto1.m3u8
            # Duplicate URL should be ignored
            #EXTINF:-1 tvg-id="Dup",Dup Channel
            https://stream.example.com/pluto1.m3u8
        """.trimIndent()

        val channels = M3uParser.parse(ByteArrayInputStream(sample.toByteArray()), "TestList")
        assertEquals(2, channels.size)
        assertEquals("SBT HD", channels[0].name)
        assertEquals("SBTNacional.br", channels[0].tvgId)
        assertEquals("Brazil", channels[0].groupTitle)
        assertEquals("https://img/sbt.png", channels[0].logoUrl)
        assertEquals("Pluto TV Cine Sucessos", channels[1].name)
        assertEquals("Filmes", channels[1].groupTitle)
    }

    @Test
    fun xmltvParserFiltersByChannelAndWindowAndComputesProgress() {
        val start = XmltvEpgParser.parseXmltvTime("20261128010000 +0000")
        val mid = XmltvEpgParser.parseXmltvTime("20261128013000 +0000")
        val end = XmltvEpgParser.parseXmltvTime("20261128020000 +0000")
        assertTrue(start > 0L && end > start)

        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <programme start="20261128010000 +0000" stop="20261128020000 +0000" channel="ch1">
                <title lang="pt">Jornal da Noite</title>
              </programme>
              <programme start="20261128010000 +0000" stop="20261128020000 +0000" channel="ignored_ch">
                <title>Outro Canal</title>
              </programme>
              <programme start="20261130100000 +0000" stop="20261130110000 +0000" channel="ch1">
                <title>Fora da Janela</title>
              </programme>
            </tv>
        """.trimIndent()

        val programs = XmltvEpgParser.parse(
            input = ByteArrayInputStream(xml.toByteArray()),
            allowedChannelIds = setOf("ch1"),
            windowStartMs = start - 3600_000L,
            windowEndMs = end + 3600_000L
        )
        assertEquals(1, programs.size)
        assertEquals("Jornal da Noite", programs[0].title)
        assertEquals(50, programs[0].progressPercent(nowMs = mid))
    }

    @Test
    fun epgProgramProgressClampsBounds() {
        val p = EpgProgram("ch1", "Filme", 1000L, 2000L)
        assertEquals(0, p.progressPercent(500L))
        assertEquals(100, p.progressPercent(3000L))
    }

    @Test
    fun epgTimeWindowFloorsToThirtyMinutesAndComputesSlots() {
        val thirtyMin = 30 * 60_000L
        val base = 1_800_000_000_000L
        val flooredBase = (base / thirtyMin) * thirtyMin
        val now = flooredBase + 15 * 60_000L
        val win = EpgTimeWindow.current(nowMs = now, hours = 3)
        assertEquals(flooredBase, win.startMs)
        assertEquals(flooredBase + 3 * 60 * 60_000L, win.endMs)
        assertEquals(6, win.slotTimestamps(30).size)
        // 15 min into a 180 min window = 1/12 = 0.08333...
        assertEquals(15f / 180f, win.fractionFor(now), 0.001f)
    }

    @Test
    fun channelDeduplicatorMergesDuplicatesPreservingBestMetadataAndBackups() {
        val raw = listOf(
            LiveChannel("1", "IPTV-org Brasil", "", "TV Cultura (1080p) [Geo-blocked]", "Brazil", "", "https://org/cultura.m3u8"),
            LiveChannel("2", "Pluto TV Brasil", "tv-cultura-br", "TV Cultura", "TV Brasileira", "https://logo/cultura.png", "https://pluto/cultura.m3u8"),
            LiveChannel("3", "Free-TV Brasil", "", "TV Cultura HD", "Brazil", "", "https://freetv/cultura.m3u8"),
            LiveChannel("4", "Free-TV Brasil", "", "SBT Ⓨ", "Brazil", "https://logo/sbt.png", "https://freetv/sbt.m3u8"),
            LiveChannel("5", "IPTV-org Brasil", "", "SBT Brasil (720p)", "Brazil", "", "https://org/sbt.m3u8")
        )
        val merged = ChannelDeduplicator.mergeAndDeduplicate(raw, epgChannelIds = setOf("tv-cultura-br"))
        assertEquals(2, merged.size)

        val cultura = merged.first { it.tvgId == "tv-cultura-br" }
        assertEquals("TV Cultura", cultura.name)
        assertEquals("https://pluto/cultura.m3u8", cultura.streamUrl)
        assertEquals("https://logo/cultura.png", cultura.logoUrl)
        assertEquals(2, cultura.backupUrls.size)
        assertEquals(3, cultura.allStreamUrls().size)

        val sbt = merged.first { it.name == "SBT" }
        assertEquals("https://freetv/sbt.m3u8", sbt.streamUrl)
        assertEquals(listOf("https://org/sbt.m3u8"), sbt.backupUrls)
    }
}
