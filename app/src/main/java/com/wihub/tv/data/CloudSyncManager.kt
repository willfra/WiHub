package com.wihub.tv.data

import android.content.Context
import com.wihub.tv.billing.AccountSessionStore
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.RemoteAccountConfig
import com.wihub.tv.billing.RemoteDeviceWallpaperMeta
import com.wihub.tv.billing.WiHubAccountClient
import com.wihub.tv.catalog.CatalogCacheManager
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.telemetry.EventThrottleGuard
import com.wihub.tv.telemetry.TelemetryReporter
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

data class SyncStatusSnapshot(
    val syncing: Boolean = false,
    val lastSyncMs: Long = 0L,
    val lastError: String? = null
)

data class CloudConfigMergeResult(
    val config: WiHubConfig,
    val changed: Boolean,
    val playlistsChanged: Boolean,
    val addonsChanged: Boolean,
    val wallpaperChanged: Boolean
)

/**
 * Coordinates offline-first bidirectional cloud synchronization for a linked WiHub account:
 * - Account-wide preferences: weather, IPTV playlists, streaming add-ons, default wallpaper.
 * - Per-device wallpaper: built-in selection or ephemeral custom photo download -> local save -> ACK.
 * - Account-wide media state: Continue Watching, Watched (movies/series/episodes), Favorites, Watch Later.
 * - Strictly device-local settings (NEVER synced or overwritten): uiScalePercent, hiddenPackages,
 *   userHiddenApps, appOrder, hdmiProfiles, knownConsoles.
 */
object CloudSyncManager {

    private const val AUTO_SYNC_THROTTLE_MS = 45_000L
    private const val MEDIA_PUSH_DEBOUNCE_MS = 1_500L
    private const val RECURRENT_FAILURE_THRESHOLD = 2

    private val syncErrorThrottle = EventThrottleGuard(15L * 60L * 1000L)
    private val consecutiveSyncFailures = AtomicInteger(0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val mediaMutex = Mutex()

    private val _status = MutableStateFlow(SyncStatusSnapshot())
    val status: StateFlow<SyncStatusSnapshot> = _status.asStateFlow()

    private val _configVersion = MutableStateFlow(0L)
    val configVersion: StateFlow<Long> = _configVersion.asStateFlow()

    @Volatile
    private var debouncedMediaPushJob: Job? = null

    @Volatile
    private var mutationHookRegistered: Boolean = false

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (!mutationHookRegistered) {
            mutationHookRegistered = true
            WatchProgressDatabase.onLocalMutationListener = {
                scheduleMediaPush(appCtx)
            }
        }
        val store = AccountSessionStore(appCtx)
        val lastMs = maxOf(store.lastConfigSyncMs, store.lastMediaSyncMs)
        if (lastMs > 0L && _status.value.lastSyncMs == 0L) {
            _status.value = _status.value.copy(lastSyncMs = lastMs)
        }
    }

    fun syncAllInBackground(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        init(appCtx)
        scope.launch {
            runCatching { syncAll(appCtx, force = force) }
        }
    }

    fun scheduleMediaPush(context: Context) {
        val appCtx = context.applicationContext
        val store = AccountSessionStore(appCtx)
        if (!store.hasCredentials()) return

        debouncedMediaPushJob?.cancel()
        debouncedMediaPushJob = scope.launch {
            delay(MEDIA_PUSH_DEBOUNCE_MS)
            runCatching { syncMediaOnly(appCtx) }
        }
    }

    fun pushAccountConfigChangeAsync(
        context: Context,
        showWeather: Boolean? = null,
        weatherAuto: Boolean? = null,
        weatherCity: String? = null,
        weatherLat: Double? = null,
        weatherLon: Double? = null,
        deviceWallpaperMode: String? = null,
        deviceWallpaperId: String? = null
    ) {
        val appCtx = context.applicationContext
        val store = AccountSessionStore(appCtx)
        if (!store.hasCredentials()) return

        scope.launch {
            val acctPatch = JSONObject().apply {
                if (showWeather != null) put("showWeather", showWeather)
                if (weatherAuto != null) put("weatherAuto", weatherAuto)
                if (weatherCity != null) put("weatherCity", weatherCity)
                if (weatherLat != null && weatherLat.isFinite()) put("weatherLat", weatherLat)
                if (weatherLon != null && weatherLon.isFinite()) put("weatherLon", weatherLon)
            }
            val wallPatch = if (deviceWallpaperMode != null) {
                JSONObject().apply {
                    put("mode", deviceWallpaperMode)
                    if (deviceWallpaperId != null) put("wallpaperId", deviceWallpaperId)
                }
            } else {
                null
            }
            if (acctPatch.length() == 0 && wallPatch == null) return@launch

            val res = WiHubAccountClient.pushRemoteConfig(
                baseUrl = store.getApiBaseUrl(),
                deviceToken = store.deviceToken,
                accountPreferences = if (acctPatch.length() > 0) acctPatch else null,
                deviceWallpaper = wallPatch
            )
            if (res?.revoked == true) {
                BillingManager.signOut(appCtx)
            } else if (res != null) {
                store.lastConfigSyncMs = System.currentTimeMillis()
                res.deviceWallpaper?.let { dw ->
                    store.deviceWallpaperMode = dw.mode
                    store.deviceWallpaperId = dw.wallpaperId
                }
            }
        }
    }

    /**
     * Propagates only the boolean diagnostics opt-in/opt-out flag to `devices.diagnostics_enabled`
     * via `PUT /api/tv/config` (zero telemetry payload) so `/admin` opt_out_count stays accurate.
     */
    fun pushDiagnosticsEnabledAsync(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        val store = AccountSessionStore(appCtx)
        if (!store.hasCredentials()) return

        scope.launch {
            val res = WiHubAccountClient.pushRemoteConfig(
                baseUrl = store.getApiBaseUrl(),
                deviceToken = store.deviceToken,
                diagnosticsEnabled = enabled
            )
            if (res?.revoked == true) {
                BillingManager.signOut(appCtx)
            }
        }
    }

    suspend fun syncAll(context: Context, force: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        val store = AccountSessionStore(appCtx)
        if (!store.hasCredentials()) return false

        val now = System.currentTimeMillis()
        val lastMs = maxOf(store.lastConfigSyncMs, store.lastMediaSyncMs)
        if (!force && lastMs > 0L && (now - lastMs) < AUTO_SYNC_THROTTLE_MS) {
            return false
        }

        return syncMutex.withLock {
            _status.value = _status.value.copy(syncing = true, lastError = null)
            var ok = false
            try {
                val cfgOk = syncConfigAndWallpaper(appCtx, store)
                val mediaOk = syncMediaOnly(appCtx, fromSyncAll = true)
                ok = cfgOk || mediaOk
                val doneAt = System.currentTimeMillis()
                if (ok) {
                    consecutiveSyncFailures.set(0)
                } else {
                    reportSyncFailureIfRecurrent(
                        stage = if (!cfgOk && !mediaOk) "sync_all" else if (!cfgOk) "config" else "media",
                        errorClass = "network_or_http"
                    )
                }
                _status.value = SyncStatusSnapshot(
                    syncing = false,
                    lastSyncMs = if (ok) doneAt else _status.value.lastSyncMs,
                    lastError = if (ok) null else "Sem conexão com a nuvem"
                )
            } catch (t: Throwable) {
                reportSyncFailureIfRecurrent(
                    stage = "sync_all",
                    errorClass = t.javaClass.simpleName
                )
                _status.value = _status.value.copy(
                    syncing = false,
                    lastError = t.message ?: "Falha ao sincronizar"
                )
            }
            ok
        }
    }

    private fun reportSyncFailureIfRecurrent(stage: String, errorClass: String) {
        val count = consecutiveSyncFailures.incrementAndGet()
        if (count >= RECURRENT_FAILURE_THRESHOLD && syncErrorThrottle.tryAcquire(stage)) {
            TelemetryReporter.recordEvent(
                "cloud_sync_error",
                JSONObject().apply {
                    put("stage", stage.take(32))
                    put("consecutiveFailures", count)
                    put("errorClass", errorClass.take(64))
                }
            )
        }
    }

    private suspend fun syncConfigAndWallpaper(
        appCtx: Context,
        store: AccountSessionStore
    ): Boolean {
        val baseUrl = store.getApiBaseUrl()
        val token = store.deviceToken
        val resp = WiHubAccountClient.fetchRemoteConfig(baseUrl, token) ?: return false
        if (resp.revoked) {
            BillingManager.signOut(appCtx)
            return false
        }

        val configStore = WiHubConfigStore(appCtx)
        var downloadedCustomNow = false

        // 1. Ephemeral wallpaper delivery: download -> save locally -> ACK (clears DB bytes)
        val dw = resp.deviceWallpaper
        if (dw != null) {
            store.deviceWallpaperMode = dw.mode
            store.deviceWallpaperId = dw.wallpaperId
            val pendingId = dw.pendingTransferId
            if (dw.mode == "custom" && !pendingId.isNullOrBlank() &&
                pendingId != store.lastDeliveredWallpaperTransferId
            ) {
                val dl = WiHubAccountClient.downloadPendingDeviceWallpaper(baseUrl, token)
                if (dl != null && dl.bytes.size >= 128) {
                    val savedOk = runCatching {
                        configStore.saveCustomWallpaper(dl.bytes)
                        true
                    }.getOrDefault(false)
                    if (savedOk) {
                        downloadedCustomNow = true
                        store.lastDeliveredWallpaperTransferId = dl.transferId
                        WiHubAccountClient.ackDeviceWallpaperDelivery(baseUrl, token, dl.transferId)
                    }
                }
            }
        }

        // 2. Merge account config & resolved device wallpaper while preserving device-local settings
        val localCfg = configStore.load()
        val hasLocalCustom = configStore.customWallpaperFile.exists() && configStore.customWallpaperFile.length() > 128
        val merged = mergeCloudConfigIntoLocal(
            local = localCfg,
            remote = resp.config,
            deviceWall = dw,
            hasLocalCustomFile = hasLocalCustom,
            remoteRules = resp.remoteRules
        )

        if (merged.changed || downloadedCustomNow) {
            configStore.save(merged.config)
            _configVersion.value = _configVersion.value + 1L
        } else if (resp.remoteRules != null) {
            RemoteRulesHolder.update(resp.remoteRules)
        }

        if (merged.playlistsChanged) {
            scope.launch { runCatching { IptvRepository(appCtx).syncIfStale(force = true) } }
        }
        if (merged.addonsChanged) {
            CatalogCacheManager.triggerBackgroundRefresh(appCtx, force = true)
        }

        store.lastConfigSyncMs = System.currentTimeMillis()
        return true
    }

    suspend fun syncMediaOnly(context: Context, fromSyncAll: Boolean = false): Boolean {
        val appCtx = context.applicationContext
        val store = AccountSessionStore(appCtx)
        if (!store.hasCredentials()) return false

        return mediaMutex.withLock {
            val db = WatchProgressDatabase.getInstance(appCtx)
            val dirtyWatch = WatchProgressDatabase.withDb { db.getDirtyWatchProgressForSync() }
            val dirtyLib = WatchProgressDatabase.withDb { db.getDirtyLibraryItemsForSync() }
            val sinceMs = store.lastMediaSyncMs

            val resp = WiHubAccountClient.syncMediaState(
                baseUrl = store.getApiBaseUrl(),
                deviceToken = store.deviceToken,
                sinceMs = sinceMs,
                watchProgress = dirtyWatch,
                libraryItems = dirtyLib
            )
            if (resp == null) {
                if (!fromSyncAll) {
                    reportSyncFailureIfRecurrent(stage = "media", errorClass = "network_or_http")
                }
                return@withLock false
            }

            if (resp.revoked) {
                BillingManager.signOut(appCtx)
                return@withLock false
            }

            WatchProgressDatabase.withDb {
                db.clearDirtyFlags(dirtyWatch, dirtyLib)
                db.mergeRemoteMediaDelta(resp.watchProgress, resp.libraryItems)
            }
            consecutiveSyncFailures.set(0)
            if (resp.serverTimeMs > 0L) {
                store.lastMediaSyncMs = resp.serverTimeMs
            } else {
                store.lastMediaSyncMs = System.currentTimeMillis()
            }
            true
        }
    }

    /**
     * Pure merge function (unit-testable on JVM) that applies account-wide settings and per-device
     * wallpaper onto [local] while guaranteeing device-local fields are NEVER overwritten:
     * `uiScalePercent`, `hiddenPackages`, `userHiddenApps`, `appOrder`, `hdmiProfiles`, `knownConsoles`.
     */
    fun mergeCloudConfigIntoLocal(
        local: WiHubConfig,
        remote: RemoteAccountConfig?,
        deviceWall: RemoteDeviceWallpaperMeta?,
        hasLocalCustomFile: Boolean,
        remoteRules: RemoteRules? = null
    ): CloudConfigMergeResult {
        var next = local
        var playlistsChanged = false
        var addonsChanged = false
        var wallpaperChanged = false

        if (remote != null) {
            val nextShowWeather = remote.showWeather
            val nextAutoLoc = remote.weatherAuto
            val hasValidCoords = remote.weatherLat != null && remote.weatherLon != null &&
                remote.weatherLat.isFinite() && remote.weatherLon.isFinite() &&
                remote.weatherLat in -90.0..90.0 && remote.weatherLon in -180.0..180.0

            val nextCity = if (!nextAutoLoc && remote.weatherCity.isNotBlank() && hasValidCoords) {
                remote.weatherCity
            } else {
                next.cityName
            }
            val nextLat = if (!nextAutoLoc && remote.weatherCity.isNotBlank() && hasValidCoords) {
                remote.weatherLat!!
            } else {
                next.latitude
            }
            val nextLon = if (!nextAutoLoc && remote.weatherCity.isNotBlank() && hasValidCoords) {
                remote.weatherLon!!
            } else {
                next.longitude
            }

            val resolvedPlaylists = if (remote.playlists.isNotEmpty()) {
                val custom = remote.playlists.map {
                    PlaylistConfig(name = it.name, m3uUrl = it.m3uUrl, epgUrl = it.epgUrl)
                }
                val customUrls = custom.map { it.m3uUrl.trim().lowercase() }.toSet()
                val defaults = WiHubConfig.DEFAULT_PLAYLISTS.filter {
                    it.m3uUrl.trim().lowercase() !in customUrls
                }
                custom + defaults
            } else {
                next.playlists
            }
            if (resolvedPlaylists != next.playlists) {
                playlistsChanged = true
            }

            val resolvedAddons = if (remote.addons.isNotEmpty()) {
                val custom = remote.addons.map {
                    AddonConfig(name = it.name, manifestUrl = it.manifestUrl, enabled = it.enabled)
                }
                val customUrls = custom.map { it.manifestUrl.trim().lowercase() }.toSet()
                val defaults = WiHubConfig.DEFAULT_ADDONS.filter {
                    it.manifestUrl.trim().lowercase() !in customUrls
                }
                custom + defaults
            } else {
                next.addons
            }
            if (resolvedAddons != next.addons) {
                addonsChanged = true
            }

            next = next.copy(
                showWeather = nextShowWeather,
                autoLocation = nextAutoLoc,
                cityName = nextCity,
                latitude = nextLat,
                longitude = nextLon,
                playlists = resolvedPlaylists,
                addons = resolvedAddons
            )
        }

        // Resolve effective wallpaper for this device
        val resolvedWallpaperId: String? = when (deviceWall?.mode) {
            "custom" -> if (hasLocalCustomFile) "custom" else (remote?.wallpaperId?.ifBlank { "auto" } ?: "auto")
            "auto" -> "auto"
            "fixed" -> deviceWall.wallpaperId.takeIf { it.isNotBlank() } ?: "auto"
            "inherit", null -> remote?.wallpaperId?.takeIf { it.isNotBlank() }
            else -> null
        }

        if (resolvedWallpaperId != null && resolvedWallpaperId != next.wallpaperId) {
            next = next.copy(wallpaperId = resolvedWallpaperId)
            wallpaperChanged = true
        }

        if (remoteRules != null && remoteRules != next.remoteRules) {
            next = next.copy(remoteRules = remoteRules)
        }

        return CloudConfigMergeResult(
            config = next,
            changed = next != local,
            playlistsChanged = playlistsChanged,
            addonsChanged = addonsChanged,
            wallpaperChanged = wallpaperChanged
        )
    }
}
