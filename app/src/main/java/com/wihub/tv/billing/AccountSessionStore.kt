package com.wihub.tv.billing

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Pure boot-time policy deciding whether the first-run account linking wizard should be displayed.
 *
 * Legacy persisted `apps_only_mode = true` is intentionally ignored so unlinked installations are
 * guided to link their account on app update/boot, while already-linked TVs never see the wizard.
 */
object FirstRunLinkPolicy {
    fun shouldShowOnboardingOnBoot(
        hasLinkedAccount: Boolean,
        deferredThisProcess: Boolean
    ): Boolean = !hasLinkedAccount && !deferredThisProcess
}

/**
 * Local persistent store for the linked WiHub TV account, signed offline license,
 * monotonic server timestamp, and 30-day Live TV session counter.
 */
class AccountSessionStore(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_DEVICE_ID, value.trim()).apply()

    var deviceToken: String
        get() = prefs.getString(KEY_DEVICE_TOKEN, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_DEVICE_TOKEN, value.trim()).apply()

    var accountEmail: String
        get() = prefs.getString(KEY_ACCOUNT_EMAIL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_ACCOUNT_EMAIL, value.trim()).apply()

    var rawLicenseToken: String
        get() = prefs.getString(KEY_LICENSE_TOKEN, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LICENSE_TOKEN, value.trim()).apply()

    var lastVerifiedServerTimeMs: Long
        get() = prefs.getLong(KEY_LAST_SERVER_TIME_MS, 0L)
        set(value) {
            val prev = lastVerifiedServerTimeMs
            if (value > prev) {
                prefs.edit().putLong(KEY_LAST_SERVER_TIME_MS, value).apply()
            }
        }

    var lastSyncedAtMs: Long
        get() = prefs.getLong(KEY_LAST_SYNCED_AT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_SYNCED_AT_MS, value).apply()

    var supportShortUrl: String
        get() = prefs.getString(KEY_SUPPORT_SHORT_URL, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_SUPPORT_SHORT_URL, value.trim()).apply()

    var lastMediaSyncMs: Long
        get() = prefs.getLong(KEY_LAST_MEDIA_SYNC_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_MEDIA_SYNC_MS, value.coerceAtLeast(0L)).apply()

    var lastConfigSyncMs: Long
        get() = prefs.getLong(KEY_LAST_CONFIG_SYNC_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_CONFIG_SYNC_MS, value.coerceAtLeast(0L)).apply()

    var lastDeliveredWallpaperTransferId: String
        get() = prefs.getString(KEY_LAST_WALLPAPER_TRANSFER_ID, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_LAST_WALLPAPER_TRANSFER_ID, value.trim()).apply()

    var deviceWallpaperMode: String
        get() = prefs.getString(KEY_DEVICE_WALLPAPER_MODE, "inherit").orEmpty()
        set(value) = prefs.edit().putString(KEY_DEVICE_WALLPAPER_MODE, value.trim()).apply()

    var deviceWallpaperId: String
        get() = prefs.getString(KEY_DEVICE_WALLPAPER_ID, "auto").orEmpty()
        set(value) = prefs.edit().putString(KEY_DEVICE_WALLPAPER_ID, value.trim()).apply()

    /**
     * Legacy persisted flag kept for backward compatibility only.
     * Boot-time onboarding visibility is now governed by [FirstRunLinkPolicy] using
     * in-memory deferral per process instead of permanently disabling onboarding on disk.
     */
    var isAppsOnlyMode: Boolean
        get() = prefs.getBoolean(KEY_APPS_ONLY_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_APPS_ONLY_MODE, value).apply()

    fun hasCredentials(): Boolean = deviceToken.length >= 16 && deviceId.isNotBlank()

    fun loadCachedEconomy(): EconomySummary? {
        val raw = prefs.getString(KEY_ECONOMY_JSON, "").orEmpty()
        if (raw.isBlank()) return null
        return runCatching { EconomySummary.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun saveCachedEconomy(summary: EconomySummary?) {
        val serialized = summary?.toJson()?.toString().orEmpty()
        prefs.edit().putString(KEY_ECONOMY_JSON, serialized).apply()
    }

    fun getApiBaseUrl(): String {
        val fileOverride = runCatching {
            val f = File(appContext.filesDir, "wihub_api_url.txt")
            if (f.exists()) f.readText(Charsets.UTF_8).trim() else ""
        }.getOrDefault("")
        if (fileOverride.startsWith("http://") || fileOverride.startsWith("https://")) {
            return fileOverride.trimEnd('/')
        }
        val prefOverride = prefs.getString(KEY_API_BASE_URL, "").orEmpty().trim()
        if (prefOverride.startsWith("http://") || prefOverride.startsWith("https://")) {
            return prefOverride.trimEnd('/')
        }
        return BillingConfig.DEFAULT_API_BASE_URL.trimEnd('/')
    }

    fun setApiBaseUrlOverride(url: String) {
        prefs.edit().putString(KEY_API_BASE_URL, url.trim().trimEnd('/')).apply()
    }

    /**
     * Stable SHA-256 hash of `ANDROID_ID` salted with a WiHub domain prefix.
     * Enforces 1 free trial per physical TV without ever exposing raw device identifiers.
     */
    @SuppressLint("HardwareIds")
    fun getDeviceHash(): String {
        val androidId = runCatching {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().trim()

        val rawSeed = if (androidId.length >= 6) {
            "wihub-device-v1:$androidId"
        } else {
            val fallback = prefs.getString(KEY_FALLBACK_DEVICE_SEED, "").orEmpty().ifBlank {
                UUID.randomUUID().toString().also {
                    prefs.edit().putString(KEY_FALLBACK_DEVICE_SEED, it).apply()
                }
            }
            "wihub-device-v1:fallback:$fallback"
        }
        return sha256Hex(rawSeed)
    }

    fun getFriendlyDeviceName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val combined = when {
            model.isEmpty() && manufacturer.isEmpty() -> "Android TV"
            model.lowercase().startsWith(manufacturer.lowercase()) -> model
            manufacturer.isEmpty() -> model
            else -> "${manufacturer.replaceFirstChar { it.uppercase() }} $model"
        }
        return combined.take(60).ifBlank { "Android TV" }
    }

    /**
     * Records a Live TV viewing session (debounced to at most 1 per 30 minutes)
     * in a rolling 30-day bucket for the transparent economy summary.
     */
    fun recordLiveSession(nowMs: Long = System.currentTimeMillis()) {
        val lastAt = prefs.getLong(KEY_LAST_LIVE_SESSION_MS, 0L)
        if (nowMs - lastAt < LIVE_SESSION_DEBOUNCE_MS) return

        val windowStart = prefs.getLong(KEY_LIVE_WINDOW_START_MS, 0L)
        val count = if (windowStart <= 0L || nowMs - windowStart > THIRTY_DAYS_MS) {
            prefs.edit().putLong(KEY_LIVE_WINDOW_START_MS, nowMs).apply()
            1
        } else {
            (prefs.getInt(KEY_LIVE_SESSIONS_COUNT, 0) + 1).coerceAtMost(500)
        }
        prefs.edit()
            .putInt(KEY_LIVE_SESSIONS_COUNT, count)
            .putLong(KEY_LAST_LIVE_SESSION_MS, nowMs)
            .apply()
    }

    fun getLiveSessions30d(nowMs: Long = System.currentTimeMillis()): Int {
        val windowStart = prefs.getLong(KEY_LIVE_WINDOW_START_MS, 0L)
        if (windowStart <= 0L || nowMs - windowStart > THIRTY_DAYS_MS) return 0
        return prefs.getInt(KEY_LIVE_SESSIONS_COUNT, 0).coerceAtLeast(0)
    }

    fun clearSession() {
        // Deliberately preserves monotonic lastVerifiedServerTimeMs and fallback seed.
        prefs.edit()
            .remove(KEY_DEVICE_ID)
            .remove(KEY_DEVICE_TOKEN)
            .remove(KEY_ACCOUNT_EMAIL)
            .remove(KEY_LICENSE_TOKEN)
            .remove(KEY_LAST_SYNCED_AT_MS)
            .remove(KEY_SUPPORT_SHORT_URL)
            .remove(KEY_ECONOMY_JSON)
            .remove(KEY_LAST_MEDIA_SYNC_MS)
            .remove(KEY_LAST_CONFIG_SYNC_MS)
            .remove(KEY_LAST_WALLPAPER_TRANSFER_ID)
            .remove(KEY_DEVICE_WALLPAPER_MODE)
            .remove(KEY_DEVICE_WALLPAPER_ID)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "wihub_account_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_TOKEN = "device_token"
        private const val KEY_ACCOUNT_EMAIL = "account_email"
        private const val KEY_LICENSE_TOKEN = "raw_license_token"
        private const val KEY_LAST_SERVER_TIME_MS = "last_server_time_ms"
        private const val KEY_LAST_SYNCED_AT_MS = "last_synced_at_ms"
        private const val KEY_SUPPORT_SHORT_URL = "support_short_url"
        private const val KEY_ECONOMY_JSON = "economy_json"
        private const val KEY_APPS_ONLY_MODE = "apps_only_mode"
        private const val KEY_API_BASE_URL = "api_base_url"
        private const val KEY_FALLBACK_DEVICE_SEED = "fallback_device_seed"
        private const val KEY_LIVE_WINDOW_START_MS = "live_window_start_ms"
        private const val KEY_LIVE_SESSIONS_COUNT = "live_sessions_count"
        private const val KEY_LAST_LIVE_SESSION_MS = "last_live_session_ms"
        private const val KEY_LAST_MEDIA_SYNC_MS = "last_media_sync_ms"
        private const val KEY_LAST_CONFIG_SYNC_MS = "last_config_sync_ms"
        private const val KEY_LAST_WALLPAPER_TRANSFER_ID = "last_wallpaper_transfer_id"
        private const val KEY_DEVICE_WALLPAPER_MODE = "device_wallpaper_mode"
        private const val KEY_DEVICE_WALLPAPER_ID = "device_wallpaper_id"
        private const val LIVE_SESSION_DEBOUNCE_MS = 30L * 60L * 1000L
        private const val THIRTY_DAYS_MS = 30L * 24L * 60L * 60L * 1000L

        fun sha256Hex(input: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val hi = (b.toInt() ushr 4) and 0xF
                val lo = b.toInt() and 0xF
                sb.append(HEX_CHARS[hi]).append(HEX_CHARS[lo])
            }
            return sb.toString()
        }

        private const val HEX_CHARS = "0123456789abcdef"
    }
}
