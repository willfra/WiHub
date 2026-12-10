package com.wihub.tv.billing

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.wihub.tv.data.PlaylistConfig
import com.wihub.tv.data.WatchProgressDatabase
import com.wihub.tv.data.WiHubConfigStore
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val _snapshot = MutableStateFlow(BillingSnapshot.unlinked())
    val snapshot: StateFlow<BillingSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        val store = AccountSessionStore(context)
        evaluateLocal(context, store)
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
        if (store.hasCredentials()) return false
        return !store.isAppsOnlyMode
    }

    fun setAppsOnlyMode(context: Context, enabled: Boolean) {
        AccountSessionStore(context).isAppsOnlyMode = enabled
    }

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
        val snap = LicenseVerifier.evaluatePayload(
            payload = payload,
            nowMs = nowMs,
            lastVerifiedServerTimeMs = store.lastVerifiedServerTimeMs,
            economy = store.loadCachedEconomy(),
            lastSyncedAtMs = store.lastSyncedAtMs
        )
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
        store.lastSyncedAtMs = System.currentTimeMillis()

        val verified = LicenseVerifier.verifyAndParse(result.licenseToken)
        if (verified != null) {
            store.lastVerifiedServerTimeMs = verified.issuedAtMs
            if (verified.supportShortUrl.isNotBlank()) {
                store.supportShortUrl = verified.supportShortUrl
            }
        }

        result.initialConfig?.let { applyInitialRemoteConfig(context, it) }
        return evaluateLocal(context, store)
    }

    private fun applyInitialRemoteConfig(context: Context, remote: InitialRemoteConfig) {
        runCatching {
            val configStore = WiHubConfigStore(context)
            var current = configStore.load()
            var changed = false

            if (remote.cityName.isNotBlank()) {
                current = current.copy(
                    cityName = remote.cityName,
                    latitude = remote.latitude ?: current.latitude,
                    longitude = remote.longitude ?: current.longitude,
                    showWeather = true
                )
                changed = true
            }

            if (remote.wallpaperId.isNotBlank()) {
                current = current.copy(wallpaperId = remote.wallpaperId)
                changed = true
            }

            if (remote.m3uUrl.isNotBlank()) {
                val normalized = remote.m3uUrl.trim()
                val alreadyExists = current.playlists.any {
                    it.m3uUrl.trim().equals(normalized, ignoreCase = true)
                }
                if (!alreadyExists) {
                    val added = PlaylistConfig(
                        name = "Minha lista IPTV",
                        m3uUrl = normalized,
                        epgUrl = remote.epgUrl.trim()
                    )
                    current = current.copy(playlists = listOf(added) + current.playlists)
                    changed = true
                }
            }

            if (changed) {
                configStore.save(current)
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
