package com.wihub.tv

import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsHiddenConfigTests {

    @Test
    fun userHiddenAppsRoundTripIsSeparateFromSystemHiddenPackages() {
        val original = WiHubConfig(
            hiddenPackages = listOf("com.wihub.tv", "com.tcl.tv"),
            userHiddenApps = listOf("com.netflix.ninja", "com.spotify.tv.android"),
            appOrder = listOf("org.smarttube.stable", "com.netflix.ninja", "com.google.android.youtube.tv")
        )

        val serialized = original.toJson().toString()
        val parsed = WiHubConfig.fromJson(serialized)

        assertEquals(listOf("com.wihub.tv", "com.tcl.tv"), parsed.hiddenPackages)
        assertEquals(listOf("com.netflix.ninja", "com.spotify.tv.android"), parsed.userHiddenApps)
        assertEquals(original.appOrder, parsed.appOrder)
    }

    @Test
    fun legacyConfigWithoutUserHiddenAppsDefaultsToEmptyList() {
        val legacyJson = """
            {
              "cityName": "Curitiba",
              "hiddenPackages": ["com.wihub.tv"],
              "appOrder": ["com.app.a", "com.app.b"]
            }
        """.trimIndent()

        val parsed = WiHubConfig.fromJson(legacyJson)
        assertTrue(parsed.userHiddenApps.isEmpty())
        assertEquals(listOf("com.wihub.tv"), parsed.hiddenPackages)
        assertEquals(listOf("com.app.a", "com.app.b"), parsed.appOrder)
    }

    @Test
    fun mergeAppOrderPreservingHiddenKeepsHiddenSlotsExact() {
        val previous = listOf("app.a", "app.b", "app.c", "app.d", "app.e")
        val hidden = setOf("app.b", "app.d")
        val reorderedVisible = listOf("app.e", "app.a", "app.c")

        val merged = WiHubConfigStore.mergeAppOrderPreservingHidden(
            previousOrder = previous,
            newVisibleOrder = reorderedVisible,
            hiddenSet = hidden
        )

        assertEquals(listOf("app.e", "app.b", "app.a", "app.d", "app.c"), merged)
    }

    @Test
    fun mergeAppOrderPreservingHiddenHandlesNewAndUninstalledApps() {
        val previous = listOf("app.a", "app.hidden", "app.b", "app.removed")
        val hidden = setOf("app.hidden")

        // app.removed was uninstalled; app.new1 and app.new2 were installed
        val mergedWithNew = WiHubConfig.mergeAppOrderPreservingHidden(
            previousOrder = previous,
            newVisibleOrder = listOf("app.b", "app.a", "app.new1", "app.new2"),
            hiddenSet = hidden
        )
        assertEquals(listOf("app.b", "app.hidden", "app.a", "app.new1", "app.new2"), mergedWithNew)

        // Two visible apps uninstalled, leaving fewer visible apps than previous slots
        val mergedWithFewer = WiHubConfig.mergeAppOrderPreservingHidden(
            previousOrder = previous,
            newVisibleOrder = listOf("app.b"),
            hiddenSet = hidden
        )
        assertEquals(listOf("app.b", "app.hidden"), mergedWithFewer)
    }

    @Test
    fun mergeAppOrderPreservingHiddenHandlesEmptyPreviousAndDuplicates() {
        val merged = WiHubConfig.mergeAppOrderPreservingHidden(
            previousOrder = emptyList(),
            newVisibleOrder = listOf("app.x", "app.hidden", "app.y", "app.x"),
            hiddenSet = setOf("app.hidden")
        )
        assertEquals(listOf("app.x", "app.y"), merged)
    }
}
