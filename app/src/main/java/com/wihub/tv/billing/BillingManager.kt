package com.wihub.tv.billing

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.wihub.tv.data.AddonConfig
import com.wihub.tv.data.CloudSyncManager
import com.wihub.tv.data.PlaylistConfig
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WiHubConfig
import com.wihub.tv.data.WiHubConfigStore
import com.wihub.tv.iptv.IptvRepository
import com.wihub.tv.telemetry.EventThrottleGuard
import com.wihub.tv.telemetry.TelemetryReporter
import java.net.URI
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide coordinator for WiHub account pairing, offline-safe signed license evaluation,
 * background entitlement sync, and Streaming Zone access enforcement.
 *
 * Key product guarantee:
 * - Page 1 (Launcher: Wallpaper, Clock, Weather, HDMI Inputs, Installed Apps) NEVER calls [ensureStreamingAccess].
 * - Streaming Zone (Page 2, Movies, Series, Live TV, Media Search) stays open during TRIAL, ACTIVE, EXEMPT,
 *   and GRACE_PERIOD (+7 days with top banner), pausing only on STREAMING_PAUSED or UNLINKED.
 */
object BillingManager {

    private const val SYNC_THROTTLE_MS = 6L * 60L * 60L * 1000L // 6 hours
    private val clockRollbackThrottle = EventThrottleGuard(30L * 60L * 1000L)
    private val offlineExpiredThrottle = EventThrottleGuard(30L * 60L * 1000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val _snapshot = MutableStateFlow(BillingSnapshot.unlinked())
    val snapshot: StateFlow<BillingSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    var onboardingDeferredThisProcess: Boolean = false

    fun init(context: Context) {
        val store = AccountSessionStore(context)
        evaluateLocal(context, store)
        CloudSyncManager.init(context)
        initialized = true
    }

    fun currentSnapshot(context: Context? = null): BillingSnapshot {
        if (!initialized && context != null) {
            init(context)
        }
        return _snapshot.value
    }

    fun shouldShowInitialOnboarding(context: Context): Boolean {
        val store = AccountSessionStore(context)
        return FirstRunLinkPolicy.shouldShowOnboardingOnBoot(
            hasLinkedAccount = store.hasCredentials(),
            deferredThisProcess = onboardingDeferredThisProcess
        )
    }

    fun deferOnboardingForThisSession() {
        onboardingDeferredThisProcess = true
    }

    fun resetOnboardingDeferral() {
        onboardingDeferredThisProcess = false
    }

    /**
     * Backward-compatible shim: deferring onboarding only lasts for the current process/boot
     * so unlinked devices are prompted again on the next restart instead of permanently skipping.
     */
    fun setAppsOnlyMode(context: Context, enabled: Boolean) {
        if (enabled) {
            deferOnboardingForThisSession()
        } else {
            resetOnboardingDeferral()
            AccountSessionStore(context).isAppsOnlyMode = false
        }
    }

    fun parsePairingPollJson(raw: String): PairingPollResult? =
        WiHubAccountClient.parsePairingPollJson(raw)

    fun getApiBaseUrl(context: Context): String = AccountSessionStore(context).getApiBaseUrl()

    fun getDeviceHash(context: Context): String = AccountSessionStore(context).getDeviceHash()

    fun getFriendlyDeviceName(context: Context): String = AccountSessionStore(context).getFriendlyDeviceName()

    fun getAppVersionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrDefault("1.17.0")

    fun recordLiveTvSession(context: Context) {
        runCatching { AccountSessionStore(context).recordLiveSession() }
    }

    fun computeLocalEconomy(context: Context): EconomySummary {
        val store = AccountSessionStore(context)
        val cached = store.loadCachedEconomy()
        if (cached != null) return cached
        val dbStats = runCatching {
            WatchProgressDatabase.getInstance(context).computeMonthlyUsageStats()
        }.getOrDefault(MonthlyUsageStats())
        val merged = dbStats.copy(liveSessions30d = store.getLiveSessions30d())
        return EconomySummary.fromUsage(merged)
    }

    /**
     * Re-evaluates the locally cached ECDSA-signed license using the current clock + monotonic
     * server timestamp. Fast, synchronous, and 100% offline-safe.
     */
    fun refreshLocalEvaluation(context: Context): BillingSnapshot {
        return evaluateLocal(context, AccountSessionStore(context))
    }

    private fun evaluateLocal(context: Context, store: AccountSessionStore): BillingSnapshot {
        if (!store.hasCredentials()) {
            val snap = BillingSnapshot.unlinked()
            _snapshot.value = snap
            return snap
        }

        val rawToken = store.rawLicenseToken
        val payload = if (rawToken.isNotBlank()) LicenseVerifier.verifyAndParse(rawToken) else null
        if (payload == null) {
            val snap = BillingSnapshot(
                state = AccessState.STREAMING_PAUSED,
                email = store.accountEmail,
                deviceId = store.deviceId,
                supportShortUrl = store.supportShortUrl.ifBlank { "${store.getApiBaseUrl()}/apoiar" },
                economy = store.loadCachedEconomy(),
                lastSyncedAtMs = store.lastSyncedAtMs,
                isOfflineExpired = true
            )
            _snapshot.value = snap
            return snap
        }

        // Reject token if it was issued for a different deviceId than our persisted credential
        if (payload.deviceId != store.deviceId) {
            val snap = BillingSnapshot.unlinked()
            _snapshot.value = snap
            return snap
        }

        val nowMs = System.currentTimeMillis()
        val lastServerMs = store.lastVerifiedServerTimeMs
        LicenseVerifier.detectClockRollback(
            nowMs = nowMs,
            lastVerifiedServerTimeMs = lastServerMs,
            issuedAtMs = payload.issuedAtMs
        )?.let { rollback ->
            if (clockRollbackThrottle.tryAcquire("clock_rollback", nowMs)) {
                TelemetryReporter.recordEvent(
                    "clock_rollback",
                    JSONObject().apply {
                        put("rollbackDeltaMs", rollback.rollbackDeltaMs)
                        put("rollbackMinutes", rollback.rollbackMinutes)
                        put("referenceSource", rollback.referenceSource)
                    }
                )
            }
        }
        val snap = LicenseVerifier.evaluatePayload(
            payload = payload,
            nowMs = nowMs,
            lastVerifiedServerTimeMs = lastServerMs,
            economy = store.loadCachedEconomy(),
            lastSyncedAtMs = store.lastSyncedAtMs
        )
        if (snap.isOfflineExpired && offlineExpiredThrottle.tryAcquire("offline_expired", nowMs)) {
            TelemetryReporter.recordEvent(
                "license_offline_expired",
                JSONObject().apply {
                    put("state", snap.state.name)
                    put("offlineValidUntilMs", payload.offlineValidUntilMs)
                }
            )
        }
        _snapshot.value = snap
        return snap
    }

    /**
     * Persists a freshly approved TV pairing, applies any optional initial configuration chosen
     * on the user's phone (weather city, wallpaper, optional M3U playlist), and emits the new snapshot.
     */
    fun onPairingApproved(context: Context, result: PairingPollResult): BillingSnapshot {
        val store = AccountSessionStore(context)
        store.deviceId = result.deviceId
        store.deviceToken = result.deviceToken
        store.accountEmail = result.email
        store.rawLicenseToken = result.licenseToken
        store.isAppsOnlyMode = false
        onboardingDeferredThisProcess = false
        store.lastSyncedAtMs = System.currentTimeMillis()

        val verified = LicenseVerifier.verifyAndParse(result.licenseToken)
        if (verified != null) {
            store.lastVerifiedServerTimeMs = verified.issuedAtMs
            if (verified.supportShortUrl.isNotBlank()) {
                store.supportShortUrl = verified.supportShortUrl
            }
        }

        result.initialConfig?.let { applyInitialRemoteConfig(context, it) }
        CloudSyncManager.syncAllInBackground(context, force = true)
        return evaluateLocal(context, store)
    }

    data class InitialConfigMergeResult(
        val config: WiHubConfig,
        val changed: Boolean,
        val shouldSyncIptv: Boolean
    )

    /**
     * Pure merge of [InitialRemoteConfig] into [current] (unit-testable on JVM).
     * Never overwrites existing coordinates with a city name that lacks valid lat/lon.
     */
    fun mergeInitialRemoteConfig(
        current: WiHubConfig,
        remote: InitialRemoteConfig
    ): InitialConfigMergeResult {
        var updated = current
        var changed = false
        var shouldSyncIptv = false

        if (remote.weatherAuto != null) {
            updated = updated.copy(
                autoLocation = remote.weatherAuto,
                showWeather = if (remote.weatherAuto) true else updated.showWeather
            )
            changed = true
        }

        val lat = remote.weatherLat
        val lon = remote.weatherLon
        val hasValidCoords = lat != null && lon != null &&
            lat.isFinite() && lon.isFinite() &&
            lat in -90.0..90.0 && lon in -180.0..180.0
        if (remote.weatherCity.isNotBlank() && hasValidCoords) {
            updated = updated.copy(
                cityName = remote.weatherCity.trim(),
                latitude = lat!!,
                longitude = lon!!,
                showWeather = true,
                autoLocation = remote.weatherAuto ?: false
            )
            changed = true
        }

        when {
            remote.wallpaperMode.equals("auto", ignoreCase = true) -> {
                updated = updated.copy(wallpaperId = "auto")
                changed = true
            }
            remote.wallpaperId.isNotBlank() -> {
                updated = updated.copy(wallpaperId = remote.wallpaperId.trim())
                changed = true
            }
        }

        if (remote.uiScalePercent != null) {
            val clamped = remote.uiScalePercent.coerceIn(85, 120)
            updated = updated.copy(uiScalePercent = clamped)
            changed = true
        }

        val normalizedM3u = remote.m3uUrl.trim()
        if (isHttpUrl(normalizedM3u)) {
            shouldSyncIptv = true
            val existingIdx = updated.playlists.indexOfFirst {
                it.m3uUrl.trim().equals(normalizedM3u, ignoreCase = true)
            }
            val cleanEpg = remote.epgUrl.trim().takeIf { isHttpUrl(it) }.orEmpty()
            if (existingIdx < 0) {
                val added = PlaylistConfig(
                    name = remote.m3uName.trim().ifBlank { "Minha lista IPTV" },
                    m3uUrl = normalizedM3u,
                    epgUrl = cleanEpg
                )
                updated = updated.copy(playlists = listOf(added) + updated.playlists)
                changed = true
            } else if (cleanEpg.isNotEmpty() && updated.playlists[existingIdx].epgUrl.isBlank()) {
                val mutablePlaylists = updated.playlists.toMutableList()
                mutablePlaylists[existingIdx] = mutablePlaylists[existingIdx].copy(epgUrl = cleanEpg)
                updated = updated.copy(playlists = mutablePlaylists)
                changed = true
            }
        }

        if (remote.addonUrls.isNotEmpty()) {
            val mergedAddons = updated.addons.toMutableList()
            val existingUrls = mergedAddons.map { it.manifestUrl.trim().lowercase() }.toMutableSet()
            var addonsAdded = false
            remote.addonUrls.forEach { rawUrl ->
                val norm = rawUrl.trim()
                if (isHttpUrl(norm) && norm.lowercase() !in existingUrls) {
                    mergedAddons.add(
                        AddonConfig(
                            name = extractAddonLabel(norm),
                            manifestUrl = norm,
                            enabled = true
                        )
                    )
                    existingUrls.add(norm.lowercase())
                    addonsAdded = true
                }
            }
            if (addonsAdded) {
                updated = updated.copy(addons = mergedAddons)
                changed = true
            }
        }

        return InitialConfigMergeResult(
            config = updated,
            changed = changed,
            shouldSyncIptv = shouldSyncIptv
        )
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun extractAddonLabel(manifestUrl: String): String {
        val host = runCatching { URI(manifestUrl).host.orEmpty() }
            .getOrDefault("")
            .removePrefix("www.")
            .trim()
        return if (host.isNotEmpty()) host else "Fonte personalizada"
    }

    private fun applyInitialRemoteConfig(context: Context, remote: InitialRemoteConfig) {
        val appCtx = context.applicationContext
        val mergeRes = runCatching {
            val configStore = WiHubConfigStore(appCtx)
            val res = mergeInitialRemoteConfig(configStore.load(), remote)
            if (res.changed) {
                configStore.save(res.config)
            }
            res
        }.getOrNull()

        if (mergeRes?.shouldSyncIptv == true) {
            scope.launch {
                runCatching { IptvRepository(appCtx).syncIfStale(force = true) }
            }
        }
    }

    /**
     * Contacts `/api/tv/entitlement` with 30-day usage telemetry to refresh the ECDSA license token,
     * support QR URL, and estimated economy report. Respects a 6h throttle unless [force] is true or
     * the account is currently in grace / paused / offline-expired state.
     */
    suspend fun syncEntitlement(context: Context, force: Boolean = false): BillingSnapshot {
        val appCtx = context.applicationContext
        val store = AccountSessionStore(appCtx)
        if (!store.hasCredentials()) {
            return evaluateLocal(appCtx, store)
        }

        val current = evaluateLocal(appCtx, store)
        val nowMs = System.currentTimeMillis()
        val needsUrgentRefresh = current.state == AccessState.GRACE_PERIOD ||
            current.state == AccessState.STREAMING_PAUSED ||
            current.isOfflineExpired
        val recentlySynced = nowMs - store.lastSyncedAtMs < SYNC_THROTTLE_MS

        if (!force && !needsUrgentRefresh && recentlySynced) {
            return current
        }

        return syncMutex.withLock {
            val dbStats = runCatching {
                WatchProgressDatabase.getInstance(appCtx).computeMonthlyUsageStats(nowMs)
            }.getOrDefault(MonthlyUsageStats())
            val usage = dbStats.copy(liveSessions30d = store.getLiveSessions30d(nowMs))

            val res = WiHubAccountClient.syncEntitlement(
                baseUrl = store.getApiBaseUrl(),
                deviceToken = store.deviceToken,
                appVersion = getAppVersionName(appCtx),
                usage30d = usage
            ) ?: return@withLock evaluateLocal(appCtx, store)

            if (res.revoked) {
                store.clearSession()
                return@withLock evaluateLocal(appCtx, store)
            }

            val parsed = LicenseVerifier.verifyAndParse(res.licenseToken)
            if (parsed != null && parsed.deviceId == store.deviceId) {
                store.rawLicenseToken = res.licenseToken
                store.lastVerifiedServerTimeMs = maxOf(res.serverTimeMs, parsed.issuedAtMs)
                store.lastSyncedAtMs = System.currentTimeMillis()
                if (res.email.isNotBlank()) store.accountEmail = res.email
                if (res.supportShortUrl.isNotBlank()) store.supportShortUrl = res.supportShortUrl
                if (res.economy != null) store.saveCachedEconomy(res.economy)
            }

            evaluateLocal(appCtx, store)
        }
    }

    fun syncInBackground(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching { syncEntitlement(appCtx, force = force) }
        }
    }

    fun signOut(context: Context) {
        val store = AccountSessionStore(context)
        store.clearSession()
        store.isAppsOnlyMode = false
        onboardingDeferredThisProcess = false
        _snapshot.value = BillingSnapshot.unlinked()
    }

    /**
     * Guards entry into the Streaming Zone (Page 2, Movies, Series, Live TV, Media Details, Player).
     * Returns `true` when streaming is permitted (TRIAL, ACTIVE, GRACE_PERIOD, EXEMPT).
     * When blocked, opens [OnboardingActivity] (if UNLINKED) or [SupportPaywallActivity] (if STREAMING_PAUSED)
     * and returns `false`.
     */
    fun ensureStreamingAccess(activity: Activity, finishIfBlocked: Boolean = false): Boolean {
        val snap = refreshLocalEvaluation(activity)
        if (snap.isStreamingAllowed) return true

        val intent = if (snap.state == AccessState.UNLINKED) {
            Intent(activity, OnboardingActivity::class.java).apply {
                putExtra(OnboardingActivity.EXTRA_FROM_STREAMING_GATE, true)
            }
        } else {
            Intent(activity, SupportPaywallActivity::class.java)
        }
        activity.startActivity(intent)
        if (finishIfBlocked) {
            activity.finish()
        }
        return false
    }

    fun openAccountOrSupport(activity: Activity) {
        val snap = refreshLocalEvaluation(activity)
        val intent = if (snap.state == AccessState.UNLINKED) {
            Intent(activity, OnboardingActivity::class.java).apply {
                putExtra(OnboardingActivity.EXTRA_FROM_STREAMING_GATE, true)
            }
        } else {
            Intent(activity, SupportPaywallActivity::class.java)
        }
        activity.startActivity(intent)
    }
}
