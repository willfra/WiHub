package com.wihub.tv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PlaylistConfig(
    val name: String,
    val m3uUrl: String,
    val epgUrl: String = ""
)

data class AddonConfig(
    val name: String,
    val manifestUrl: String,
    val enabled: Boolean = true
)

data class KnownLanConsole(
    val consoleId: String,
    val kind: String,          // "xbox" or "playstation"
    val name: String,          // Friendly name ("Xbox One", "Xbox Series X", "PS5", ...)
    val liveId: String = "",   // Xbox Live ID (0xDD02 Power On) or PS host-id
    val lastIp: String = "",   // Last known LAN IP (auto-updated across DHCP changes)
    val boundPortKey: String = "", // e.g. "hdmi_1" (auto-correlated or adjusted via long-press OK)
    val lastSeenAt: Long = 0L
)

data class RemoteRules(
    val version: Int = 1,
    val demotedStreamHosts: List<String> = emptyList(),
    val blockedStreamHosts: List<String> = emptyList(),
    val deadIptvHosts: List<String> = listOf("otteravision.com"),
    val updatedAt: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", version)
        put("demotedStreamHosts", JSONArray(demotedStreamHosts))
        put("blockedStreamHosts", JSONArray(blockedStreamHosts))
        put("deadIptvHosts", JSONArray(deadIptvHosts))
        put("updatedAt", updatedAt)
    }

    companion object {
        fun fromJson(obj: JSONObject?): RemoteRules {
            if (obj == null) return RemoteRules()
            fun readList(key: String, fallback: List<String> = emptyList()): List<String> {
                val arr = obj.optJSONArray(key) ?: return fallback
                val out = LinkedHashSet<String>()
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim().lowercase()
                    if (v.isNotEmpty() && v != "custom_host") out.add(v)
                }
                return out.toList()
            }
            return RemoteRules(
                version = obj.optInt("version", 1).coerceAtLeast(1),
                demotedStreamHosts = readList("demotedStreamHosts"),
                blockedStreamHosts = readList("blockedStreamHosts"),
                deadIptvHosts = readList("deadIptvHosts", listOf("otteravision.com")),
                updatedAt = obj.optString("updatedAt", "").trim().takeUnless { it == "null" }.orEmpty()
            )
        }
    }
}

/**
 * Process-wide in-memory mirror of the disk-persisted [RemoteRules], initialized at app boot
 * before the first `/api/tv/config` sync and refreshed whenever cloud sync delivers updates.
 */
object RemoteRulesHolder {
    @Volatile
    private var current: RemoteRules = RemoteRules()

    fun get(): RemoteRules = current

    fun update(rules: RemoteRules) {
        current = rules
    }

    fun loadFromStore(context: Context) {
        val cfg = runCatching { WiHubConfigStore(context.applicationContext).load() }.getOrNull()
        if (cfg != null) {
            current = cfg.remoteRules
        }
    }
}

data class WiHubConfig(
    val cityName: String = "São Paulo",
    val latitude: Double = -23.5505,
    val longitude: Double = -46.6333,
    val showWeather: Boolean = true,
    val autoLocation: Boolean = false,
    val wallpaperId: String = "auto", // "auto", built-in WallpaperCatalog id, or "custom"
    val uiScalePercent: Int = UiScalePreferences.DEFAULT_PERCENT,
    val hiddenPackages: List<String> = DEFAULT_HIDDEN_PACKAGES,
    val userHiddenApps: List<String> = emptyList(),
    val appOrder: List<String> = emptyList(),
    val playlists: List<PlaylistConfig> = DEFAULT_PLAYLISTS,
    val addons: List<AddonConfig> = DEFAULT_ADDONS,
    val hdmiProfiles: List<HdmiPortProfile> = DEFAULT_HDMI_PROFILES,
    val knownConsoles: List<KnownLanConsole> = emptyList(),
    val diagnosticsEnabled: Boolean = true,
    val remoteRules: RemoteRules = RemoteRules(),
    val fenixMigrated: Boolean = true,
    val sourcesMigrationVersion: Int = CURRENT_SOURCES_VERSION
) {
    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("cityName", cityName)
        obj.put("latitude", latitude)
        obj.put("longitude", longitude)
        obj.put("showWeather", showWeather)
        obj.put("autoLocation", autoLocation)
        obj.put("wallpaperId", wallpaperId)
        obj.put("uiScalePercent", uiScalePercent.coerceIn(UiScalePreferences.MIN_PERCENT, UiScalePreferences.MAX_PERCENT))
        obj.put("hiddenPackages", JSONArray(hiddenPackages))
        obj.put("userHiddenApps", JSONArray(userHiddenApps))
        obj.put("appOrder", JSONArray(appOrder))
        obj.put("diagnosticsEnabled", diagnosticsEnabled)
        obj.put("remoteRules", remoteRules.toJson())
        obj.put("fenixMigrated", fenixMigrated)
        obj.put("sourcesMigrationVersion", sourcesMigrationVersion)

        val hpArr = JSONArray()
        hdmiProfiles.forEach { hp ->
            hpArr.put(JSONObject().apply {
                put("portKey", hp.portKey)
                put("label", hp.label)
                put("kind", hp.kind)
            })
        }
        obj.put("hdmiProfiles", hpArr)

        val kcArr = JSONArray()
        knownConsoles.forEach { kc ->
            kcArr.put(JSONObject().apply {
                put("consoleId", kc.consoleId)
                put("kind", kc.kind)
                put("name", kc.name)
                put("liveId", kc.liveId)
                put("lastIp", kc.lastIp)
                put("boundPortKey", kc.boundPortKey)
                put("lastSeenAt", kc.lastSeenAt)
            })
        }
        obj.put("knownConsoles", kcArr)

        val plArr = JSONArray()
        playlists.forEach { p ->
            plArr.put(JSONObject().apply {
                put("name", p.name)
                put("m3uUrl", p.m3uUrl)
                put("epgUrl", p.epgUrl)
            })
        }
        obj.put("playlists", plArr)

        val adArr = JSONArray()
        addons.forEach { a ->
            adArr.put(JSONObject().apply {
                put("name", a.name)
                put("manifestUrl", a.manifestUrl)
                put("enabled", a.enabled)
            })
        }
        obj.put("addons", adArr)
        return obj
    }

    companion object {
        val DEFAULT_HIDDEN_PACKAGES = listOf(
            "com.wihub.tv",
            "com.gathin.tvhome",
            "com.tcl.tv",
            "com.tcl.usercenter",
            "com.tcl.smartalexa",
            "com.tcl.dashboard",
            "com.tcl.suspension",
            "com.tcl.messagebox",
            "com.tcl.initsetup",
            "com.tcl.micmanager",
            "com.tcl.rc.ota",
            "com.tcl.tcl_bt_rcu_service",
            "com.tcl.useragreement",
            "com.tcl.settings"
        )

        const val CURRENT_SOURCES_VERSION = 3

        val DEFAULT_PLAYLISTS = listOf(
            PlaylistConfig(
                name = "Pluto TV Brasil",
                m3uUrl = "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_br.m3u",
                epgUrl = "https://i.mjh.nz/PlutoTV/br.xml"
            ),
            PlaylistConfig(
                name = "Samsung TV Plus Brasil",
                m3uUrl = "https://www.apsattv.com/ssungbra.m3u",
                epgUrl = ""
            ),
            PlaylistConfig(
                name = "Free-TV Brasil",
                m3uUrl = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlists/playlist_brazil.m3u8",
                epgUrl = ""
            ),
            PlaylistConfig(
                name = "IPTV-com Brasil",
                m3uUrl = "https://raw.githubusercontent.com/iptv-com/iptv/main/lists/brazil.m3u",
                epgUrl = ""
            ),
            PlaylistConfig(
                name = "IPTV-org Brasil",
                m3uUrl = "https://iptv-org.github.io/iptv/countries/br.m3u",
                epgUrl = ""
            )
        )

        const val LEGACY_FENIXFLIX_MANIFEST_URL = "https://fenixflix.fenixhub.online/manifest.json"
        const val FENIXFLIX_MANIFEST_URL =
            "https://fenixflix.fenixhub.online/qualities=1080p,720p,480p,4k%7Caudio=dub,leg,dual%7Ccatalogs=populares_fenix,recentes_servidor%7Cfallback=1/manifest.json"
        const val IRACEMAFLIX_MANIFEST_URL = "https://iracemaflix-addon.eu.cc/manifest.json"
        const val MICO_LEAO_MANIFEST_URL = "https://27a5b2bfe3c0-stremio-brazilian-addon.baby-beamup.club/manifest.json"
        const val IMDB_CATALOGS_MANIFEST_URL = "https://1fe84bc728af-imdb-catalogs.baby-beamup.club/manifest.json"

        val DEFAULT_ADDONS = listOf(
            AddonConfig(
                name = "FenixFlix (PT-BR)",
                manifestUrl = FENIXFLIX_MANIFEST_URL,
                enabled = true
            ),
            AddonConfig(
                name = "Iracemaflix (PT-BR)",
                manifestUrl = IRACEMAFLIX_MANIFEST_URL,
                enabled = true
            ),
            AddonConfig(
                name = "Mico-Leão Dublado (PT-BR)",
                manifestUrl = MICO_LEAO_MANIFEST_URL,
                enabled = true
            ),
            AddonConfig(
                name = "IMDb Catalogs",
                manifestUrl = IMDB_CATALOGS_MANIFEST_URL,
                enabled = true
            ),
            AddonConfig(
                name = "Cinemeta (IMDb Oficial)",
                manifestUrl = "https://v3-cinemeta.strem.io/manifest.json",
                enabled = true
            )
        )

        val DEFAULT_HDMI_PROFILES = listOf(
            HdmiPortProfile(portKey = "hdmi_1", label = "Xbox", kind = "xbox"),
            HdmiPortProfile(portKey = "hdmi_2", label = "Notebook", kind = "notebook")
        )

        fun fromJson(raw: String): WiHubConfig {
            val obj = JSONObject(raw)
            val hidden = mutableListOf<String>()
            obj.optJSONArray("hiddenPackages")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { hidden.add(it) }
                }
            }
            val userHiddenApps = mutableListOf<String>()
            obj.optJSONArray("userHiddenApps")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { userHiddenApps.add(it) }
                }
            }
            val appOrder = mutableListOf<String>()
            obj.optJSONArray("appOrder")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { appOrder.add(it) }
                }
            }
            val playlists = mutableListOf<PlaylistConfig>()
            obj.optJSONArray("playlists")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val p = arr.optJSONObject(i) ?: continue
                    val url = p.optString("m3uUrl").trim()
                    if (url.isNotEmpty()) {
                        playlists.add(
                            PlaylistConfig(
                                name = p.optString("name", "Playlist ${i + 1}").trim(),
                                m3uUrl = url,
                                epgUrl = p.optString("epgUrl", "").trim()
                            )
                        )
                    }
                }
            }
            val addons = mutableListOf<AddonConfig>()
            obj.optJSONArray("addons")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    val rawUrl = a.optString("manifestUrl").trim()
                    if (rawUrl.isNotEmpty()) {
                        // Migrate unconfigured FenixFlix root URL (blocked since FenixFlix v1.3.1)
                        // to its official public configured manifest URL without touching custom tokens.
                        val normalizedUrl = if (
                            rawUrl.equals(LEGACY_FENIXFLIX_MANIFEST_URL, ignoreCase = true) ||
                            rawUrl.equals("http://fenixflix.fenixhub.online/manifest.json", ignoreCase = true)
                        ) {
                            FENIXFLIX_MANIFEST_URL
                        } else {
                            rawUrl
                        }
                        addons.add(
                            AddonConfig(
                                name = a.optString("name", "Add-on ${i + 1}").trim(),
                                manifestUrl = normalizedUrl,
                                enabled = a.optBoolean("enabled", true)
                            )
                        )
                    }
                }
            }
            val fenixMigrated = obj.optBoolean("fenixMigrated", false)
            val savedMigrationVer = obj.optInt("sourcesMigrationVersion", if (fenixMigrated) 1 else 0)

            val resolvedAddons = if (obj.has("addons")) {
                if (savedMigrationVer < CURRENT_SOURCES_VERSION) {
                    val merged = addons.toMutableList()
                    val existingUrls = merged.map { it.manifestUrl.trim().lowercase() }.toMutableSet()
                    DEFAULT_ADDONS.forEach { def ->
                        if (def.manifestUrl.trim().lowercase() !in existingUrls) {
                            merged.add(def)
                            existingUrls.add(def.manifestUrl.trim().lowercase())
                        }
                    }
                    merged
                } else {
                    addons
                }
            } else {
                DEFAULT_ADDONS
            }

            val resolvedPlaylists = if (obj.has("playlists")) {
                if (savedMigrationVer < CURRENT_SOURCES_VERSION) {
                    val merged = playlists.toMutableList()
                    val existingUrls = merged.map { it.m3uUrl.trim().lowercase() }.toMutableSet()
                    DEFAULT_PLAYLISTS.forEach { def ->
                        if (def.m3uUrl.trim().lowercase() !in existingUrls) {
                            merged.add(def)
                            existingUrls.add(def.m3uUrl.trim().lowercase())
                        }
                    }
                    merged
                } else {
                    playlists
                }
            } else {
                DEFAULT_PLAYLISTS
            }

            val hdmiProfiles = mutableListOf<HdmiPortProfile>()
            obj.optJSONArray("hdmiProfiles")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val hp = arr.optJSONObject(i) ?: continue
                    val portKey = hp.optString("portKey").trim()
                    if (portKey.isNotEmpty()) {
                        hdmiProfiles.add(
                            HdmiPortProfile(
                                portKey = portKey,
                                label = hp.optString("label", "").trim(),
                                kind = hp.optString("kind", "auto").trim()
                            )
                        )
                    }
                }
            }
            val knownConsoles = mutableListOf<KnownLanConsole>()
            obj.optJSONArray("knownConsoles")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val kc = arr.optJSONObject(i) ?: continue
                    val cid = kc.optString("consoleId").trim()
                    if (cid.isNotEmpty()) {
                        knownConsoles.add(
                            KnownLanConsole(
                                consoleId = cid,
                                kind = kc.optString("kind", "xbox").trim(),
                                name = kc.optString("name", "Xbox").trim(),
                                liveId = kc.optString("liveId", "").trim(),
                                lastIp = kc.optString("lastIp", "").trim(),
                                boundPortKey = kc.optString("boundPortKey", "").trim(),
                                lastSeenAt = kc.optLong("lastSeenAt", 0L)
                            )
                        )
                    }
                }
            }
            val rawWall = obj.optString("wallpaperId", "auto")
            val migratedWall = if (rawWall == "alps" || rawWall == "emerald_lake") "auto" else rawWall
            val scalePct = obj.optInt("uiScalePercent", UiScalePreferences.DEFAULT_PERCENT)
                .coerceIn(UiScalePreferences.MIN_PERCENT, UiScalePreferences.MAX_PERCENT)
            return WiHubConfig(
                cityName = obj.optString("cityName", "São Paulo"),
                latitude = obj.optDouble("latitude", -23.5505),
                longitude = obj.optDouble("longitude", -46.6333),
                showWeather = obj.optBoolean("showWeather", true),
                autoLocation = obj.optBoolean("autoLocation", false),
                wallpaperId = migratedWall,
                uiScalePercent = scalePct,
                hiddenPackages = if (obj.has("hiddenPackages")) hidden else DEFAULT_HIDDEN_PACKAGES,
                userHiddenApps = userHiddenApps.distinct(),
                appOrder = appOrder,
                playlists = resolvedPlaylists,
                addons = resolvedAddons,
                hdmiProfiles = if (obj.has("hdmiProfiles")) hdmiProfiles else DEFAULT_HDMI_PROFILES,
                knownConsoles = knownConsoles,
                diagnosticsEnabled = obj.optBoolean("diagnosticsEnabled", true),
                remoteRules = RemoteRules.fromJson(obj.optJSONObject("remoteRules")),
                fenixMigrated = true,
                sourcesMigrationVersion = CURRENT_SOURCES_VERSION
            )
        }

        /**
         * Merges a newly reordered list of visible apps into [previousOrder] while preserving
         * the exact slot positions of packages currently in [hiddenSet].
         */
        fun mergeAppOrderPreservingHidden(
            previousOrder: List<String>,
            newVisibleOrder: List<String>,
            hiddenSet: Set<String>
        ): List<String> {
            val cleanVisible = LinkedHashSet<String>()
            newVisibleOrder.forEach { pkg ->
                val trimmed = pkg.trim()
                if (trimmed.isNotEmpty() && trimmed !in hiddenSet) {
                    cleanVisible.add(trimmed)
                }
            }
            val visibleIter = cleanVisible.iterator()
            val result = ArrayList<String>(previousOrder.size + cleanVisible.size)
            val seen = HashSet<String>()

            for (rawPkg in previousOrder) {
                val pkg = rawPkg.trim()
                if (pkg.isEmpty() || pkg in seen) continue
                if (pkg in hiddenSet) {
                    result.add(pkg)
                    seen.add(pkg)
                } else {
                    while (visibleIter.hasNext()) {
                        val nextVisible = visibleIter.next()
                        if (nextVisible !in seen) {
                            result.add(nextVisible)
                            seen.add(nextVisible)
                            break
                        }
                    }
                }
            }

            while (visibleIter.hasNext()) {
                val remaining = visibleIter.next()
                if (remaining !in seen) {
                    result.add(remaining)
                    seen.add(remaining)
                }
            }

            return result
        }
    }
}

object UiScalePreferences {
    private const val PREFS_NAME = "wihub_ui_prefs"
    private const val KEY_SCALE_PERCENT = "ui_scale_percent"
    const val DEFAULT_PERCENT = 100
    const val MIN_PERCENT = 80
    const val MAX_PERCENT = 135
    const val STEP_PERCENT = 5

    fun getPercent(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_SCALE_PERCENT, DEFAULT_PERCENT).coerceIn(MIN_PERCENT, MAX_PERCENT)
    }

    fun setPercent(context: Context, percent: Int): Int {
        val clamped = percent.coerceIn(MIN_PERCENT, MAX_PERCENT)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SCALE_PERCENT, clamped)
            .apply()
        return clamped
    }
}

class WiHubConfigStore(private val context: Context) {
    private val configFile: File
        get() = File(context.filesDir, "wihub_config.json")

    val customWallpaperFile: File
        get() = File(context.filesDir, "custom_wallpaper.img")

    @Synchronized
    fun load(): WiHubConfig {
        if (!configFile.exists()) return WiHubConfig(uiScalePercent = UiScalePreferences.getPercent(context))
        return runCatching { WiHubConfig.fromJson(configFile.readText(Charsets.UTF_8)) }
            .getOrDefault(WiHubConfig())
    }

    @Synchronized
    fun loadWithMigrationCheck(): Pair<WiHubConfig, Boolean> {
        if (!configFile.exists()) {
            return WiHubConfig(uiScalePercent = UiScalePreferences.getPercent(context)) to false
        }
        return runCatching {
            val raw = configFile.readText(Charsets.UTF_8)
            val parsed = WiHubConfig.fromJson(raw)
            val obj = JSONObject(raw)
            val savedVer = obj.optInt(
                "sourcesMigrationVersion",
                if (obj.optBoolean("fenixMigrated", false)) 1 else 0
            )
            val rawWall = obj.optString("wallpaperId", "auto")
            val hasLegacyFenix = raw.contains(WiHubConfig.LEGACY_FENIXFLIX_MANIFEST_URL, ignoreCase = true) ||
                raw.contains("http://fenixflix.fenixhub.online/manifest.json", ignoreCase = true)
            val needsMigration = savedVer < WiHubConfig.CURRENT_SOURCES_VERSION ||
                rawWall == "alps" ||
                rawWall == "emerald_lake" ||
                hasLegacyFenix
            parsed to needsMigration
        }.getOrElse {
            WiHubConfig() to false
        }
    }

    @Synchronized
    fun save(config: WiHubConfig) {
        UiScalePreferences.setPercent(context, config.uiScalePercent)
        RemoteRulesHolder.update(config.remoteRules)
        val tmp = File(context.filesDir, "wihub_config.tmp")
        tmp.writeText(config.toJson().toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(configFile)) {
            configFile.writeText(config.toJson().toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }

    @Synchronized
    fun saveCustomWallpaper(bytes: ByteArray) {
        val tmp = File(context.filesDir, "custom_wallpaper.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(customWallpaperFile)
    }

    companion object {
        fun mergeAppOrderPreservingHidden(
            previousOrder: List<String>,
            newVisibleOrder: List<String>,
            hiddenSet: Set<String>
        ): List<String> = WiHubConfig.mergeAppOrderPreservingHidden(
            previousOrder = previousOrder,
            newVisibleOrder = newVisibleOrder,
            hiddenSet = hiddenSet
        )
    }
}
