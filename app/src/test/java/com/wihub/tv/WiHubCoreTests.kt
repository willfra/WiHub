package com.wihub.tv

import com.wihub.tv.data.AddonConfig
import com.wihub.tv.data.HdmiPortProfile
import com.wihub.tv.data.PlaylistConfig
import com.wihub.tv.data.SmartDeviceKind
import com.wihub.tv.data.SmartDeviceMonitor
import com.wihub.tv.data.WallpaperCatalog
import com.wihub.tv.data.WeatherCodeMapper
import com.wihub.tv.data.WeatherIconType
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.ui.AcrylicBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WiHubCoreTests {

    @Test
    fun configRoundTripPreservesAllFields() {
        val original = WiHubConfig(
            cityName = "Curitiba",
            latitude = -25.4284,
            longitude = -49.2733,
            showWeather = false,
            wallpaperId = "night_coast",
            hiddenPackages = listOf("com.tcl.messagebox", "com.wihub.tv"),
            playlists = listOf(
                PlaylistConfig("Brasil", "https://example.com/br.m3u", "https://example.com/br.xml")
            ),
            addons = listOf(
                AddonConfig("Cinemeta", "https://v3-cinemeta.strem.io/manifest.json", enabled = true)
            )
        )

        val serialized = original.toJson().toString()
        val restored = WiHubConfig.fromJson(serialized)

        assertEquals("Curitiba", restored.cityName)
        assertEquals(-25.4284, restored.latitude, 0.0001)
        assertEquals(-49.2733, restored.longitude, 0.0001)
        assertFalse(restored.showWeather)
        assertEquals("night_coast", restored.wallpaperId)
        assertEquals(2, restored.hiddenPackages.size)
        assertEquals(1, restored.playlists.size)
        assertEquals("https://example.com/br.xml", restored.playlists[0].epgUrl)
        assertEquals(1, restored.addons.size)
        assertTrue(restored.addons[0].enabled)
    }

    @Test
    fun weatherCodeMapperReturnsPortugueseDescriptionsAndIcons() {
        val (sunDesc, sunIcon) = WeatherCodeMapper.map(0)
        assertEquals("Céu limpo", sunDesc)
        assertEquals(WeatherIconType.SUN, sunIcon)

        val (cloudDesc, cloudIcon) = WeatherCodeMapper.map(2)
        assertEquals("Parcialmente nublado", cloudDesc)
        assertEquals(WeatherIconType.CLOUD, cloudIcon)

        val (rainDesc, rainIcon) = WeatherCodeMapper.map(63)
        assertEquals("Chuva", rainDesc)
        assertEquals(WeatherIconType.RAIN, rainIcon)

        val (stormDesc, stormIcon) = WeatherCodeMapper.map(95)
        assertEquals("Tempestade", stormDesc)
        assertEquals(WeatherIconType.RAIN, stormIcon)
    }

    @Test
    fun acrylicBoxBlurSmoothsHighContrastStepPreservingOpaqueAlpha() {
        val w = 16
        val h = 16
        val src = IntArray(w * h) { idx ->
            if ((idx % w) < w / 2) 0xFF0000FF.toInt() else 0xFFFF0000.toInt()
        }
        val blurred = AcrylicBackdrop.boxBlur3Pass(src, w, h, radius = 3)
        assertEquals(src.size, blurred.size)
        val midPixel = blurred[(h / 2) * w + (w / 2)]
        val alpha = (midPixel ushr 24) and 0xFF
        val red = (midPixel ushr 16) and 0xFF
        val blue = midPixel and 0xFF
        assertEquals(255, alpha)
        assertTrue("Expected red channel blended at boundary, got $red", red in 40..230)
        assertTrue("Expected blue channel blended at boundary, got $blue", blue in 20..220)
    }

    @Test
    fun smartDeviceClassifierDetectsCecAndPortProfiles() {
        val profiles = listOf(
            HdmiPortProfile("hdmi_1", "Notebook", "notebook"),
            HdmiPortProfile("hdmi_2", "Xbox", "xbox")
        )

        val (cecTitle, cecKind) = SmartDeviceMonitor.classifyHdmiDevice(
            cecName = "Xbox Series X",
            customLabel = "",
            portLabel = "HDMI 3",
            profiles = profiles
        )
        assertEquals("Xbox Series X", cecTitle)
        assertEquals(SmartDeviceKind.XBOX, cecKind)

        val (laptopTitle, laptopKind) = SmartDeviceMonitor.classifyHdmiDevice(
            cecName = "",
            customLabel = "",
            portLabel = "HDMI 1",
            profiles = profiles
        )
        assertEquals("Notebook", laptopTitle)
        assertEquals(SmartDeviceKind.NOTEBOOK, laptopKind)

        val (psTitle, psKind) = SmartDeviceMonitor.classifyHdmiDevice(
            cecName = "PlayStation 5",
            customLabel = "",
            portLabel = "HDMI 2",
            profiles = profiles
        )
        assertEquals("PlayStation 5", psTitle)
        assertEquals(SmartDeviceKind.PLAYSTATION, psKind)
    }

    @Test
    fun wallpaperCatalogSwitchesBetweenDayAndNightByHour() {
        val morning = WallpaperCatalog.resolve("auto", hourOfDay = 10)
        assertFalse(morning.isNight)

        val evening = WallpaperCatalog.resolve("auto", hourOfDay = 21)
        assertTrue(evening.isNight)

        val lateNight = WallpaperCatalog.resolve("auto", hourOfDay = 2)
        assertTrue(lateNight.isNight)

        val explicit = WallpaperCatalog.resolve("day_leaf", hourOfDay = 22)
        assertEquals("day_leaf", explicit.id)
    }

    @Test
    fun configMigrationAddsNewSourcesWithoutOverwritingCustomEntries() {
        val legacyJson = """
            {
              "cityName": "Curitiba",
              "fenixMigrated": true,
              "playlists": [
                {"name": "Minha Lista Custom", "m3uUrl": "https://custom.local/tv.m3u", "epgUrl": ""}
              ],
              "addons": [
                {"name": "Meu Addon", "manifestUrl": "https://custom.local/manifest.json", "enabled": true}
              ]
            }
        """.trimIndent()
        val migrated = WiHubConfig.fromJson(legacyJson)
        assertEquals(WiHubConfig.CURRENT_SOURCES_VERSION, migrated.sourcesMigrationVersion)
        assertTrue(migrated.playlists.any { it.m3uUrl == "https://custom.local/tv.m3u" })
        assertTrue(migrated.playlists.any { it.name.contains("Samsung TV Plus") })
        assertTrue(migrated.playlists.any { it.name.contains("IPTV-org") })
        assertTrue(migrated.addons.any { it.manifestUrl == "https://custom.local/manifest.json" })
        assertTrue(migrated.addons.any { it.manifestUrl.contains("iracemaflix") })
        assertTrue(migrated.addons.any { it.manifestUrl.contains("imdb-catalogs") })
    }
}
