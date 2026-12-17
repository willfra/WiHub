package com.wihub.tv.billing

import org.json.JSONObject

enum class AccessState {
    UNLINKED,
    TRIAL,
    ACTIVE,
    GRACE_PERIOD,
    STREAMING_PAUSED,
    EXEMPT;

    companion object {
        fun fromWire(raw: String?): AccessState = when (raw?.trim()?.uppercase()) {
            "TRIAL" -> TRIAL
            "ACTIVE" -> ACTIVE
            "GRACE_PERIOD" -> GRACE_PERIOD
            "STREAMING_PAUSED" -> STREAMING_PAUSED
            "EXEMPT" -> EXEMPT
            else -> UNLINKED
        }
    }
}

data class LicensePayload(
    val version: Int,
    val userId: String,
    val email: String,
    val deviceId: String,
    val serverStatus: AccessState,
    val isExempt: Boolean,
    val trialEndsAtMs: Long,
    val paidUntilMs: Long,
    val graceEndsAtMs: Long,
    val issuedAtMs: Long,
    val offlineValidUntilMs: Long,
    val supportShortUrl: String
)

data class MonthlyUsageStats(
    val titlesWatched30d: Int = 0,
    val minutesWatched30d: Int = 0,
    val liveSessions30d: Int = 0
)

data class EconomySummary(
    val titlesWatched30d: Int,
    val minutesWatched30d: Int,
    val hoursFormatted: String,
    val liveSessions30d: Int,
    val estimatedMarketMinBrl: Int,
    val estimatedMarketMaxBrl: Int,
    val headline: String,
    val comparisonLine: String,
    val supportCallout: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("titlesWatched30d", titlesWatched30d)
        put("minutesWatched30d", minutesWatched30d)
        put("hoursFormatted", hoursFormatted)
        put("liveSessions30d", liveSessions30d)
        put("estimatedMarketMinBrl", estimatedMarketMinBrl)
        put("estimatedMarketMaxBrl", estimatedMarketMaxBrl)
        put("headline", headline)
        put("comparisonLine", comparisonLine)
        put("supportCallout", supportCallout)
    }

    companion object {
        fun fromJson(obj: JSONObject?): EconomySummary? {
            if (obj == null) return null
            val headline = obj.optString("headline").trim()
            if (headline.isEmpty()) return null
            return EconomySummary(
                titlesWatched30d = obj.optInt("titlesWatched30d", 0).coerceAtLeast(0),
                minutesWatched30d = obj.optInt("minutesWatched30d", 0).coerceAtLeast(0),
                hoursFormatted = obj.optString("hoursFormatted", "0min"),
                liveSessions30d = obj.optInt("liveSessions30d", 0).coerceAtLeast(0),
                estimatedMarketMinBrl = obj.optInt("estimatedMarketMinBrl", 150),
                estimatedMarketMaxBrl = obj.optInt("estimatedMarketMaxBrl", 240),
                headline = headline,
                comparisonLine = obj.optString(
                    "comparisonLine",
                    "Assinar separadamente os principais serviços de streaming e TV por assinatura costuma custar entre R$ 150 e R$ 240 por mês."
                ),
                supportCallout = obj.optString(
                    "supportCallout",
                    "No WiHub não existe preço fixo: você escolhe quanto faz sentido contribuir este mês (qualquer valor a partir de R$ 1,00 via PIX ou Cartão)."
                )
            )
        }

        /**
         * Local fallback matching `web/lib/economy.ts` so the TV always shows accurate,
         * transparent savings context even before an online entitlement sync completes.
         */
        fun fromUsage(usage: MonthlyUsageStats): EconomySummary {
            val titles = usage.titlesWatched30d.coerceAtLeast(0)
            val minutes = usage.minutesWatched30d.coerceAtLeast(0)
            val live = usage.liveSessions30d.coerceAtLeast(0)

            val hours = minutes / 60
            val remMin = minutes % 60
            val hoursFormatted = when {
                hours > 0 && remMin > 0 -> "${hours}h ${remMin}min"
                hours > 0 -> "${hours}h"
                else -> "${minutes}min"
            }

            val hasVod = titles > 0 || minutes >= 30
            val hasLive = live > 0
            val (minBrl, maxBrl) = when {
                hasVod && hasLive -> 210 to 320
                titles >= 12 || hours >= 20 -> 190 to 280
                else -> 150 to 240
            }

            val headline = when {
                titles > 0 && minutes >= 15 ->
                    "Nos últimos 30 dias você assistiu $titles título(s) ($hoursFormatted) no WiHub."
                live > 0 ->
                    "Você acompanhou $live sessões de TV ao vivo no WiHub neste mês."
                else ->
                    "Todo o seu entretenimento reunido em um só lugar, direto na TV."
            }

            val comparisonLine =
                "Assinar separadamente os principais serviços de streaming e TV por assinatura costuma custar entre R$ $minBrl e R$ $maxBrl por mês."

            val supportCallout =
                "No WiHub não existe preço fixo: você escolhe quanto faz sentido contribuir este mês (qualquer valor a partir de R$ 1,00 via PIX ou Cartão)."

            return EconomySummary(
                titlesWatched30d = titles,
                minutesWatched30d = minutes,
                hoursFormatted = hoursFormatted,
                liveSessions30d = live,
                estimatedMarketMinBrl = minBrl,
                estimatedMarketMaxBrl = maxBrl,
                headline = headline,
                comparisonLine = comparisonLine,
                supportCallout = supportCallout
            )
        }
    }
}

data class InitialRemoteConfig(
    val weatherCity: String = "",
    val weatherLat: Double? = null,
    val weatherLon: Double? = null,
    val weatherAuto: Boolean? = null,
    val wallpaperMode: String = "",
    val wallpaperId: String = "",
    val uiScalePercent: Int? = null,
    val m3uUrl: String = "",
    val m3uName: String = "",
    val epgUrl: String = "",
    val addonUrls: List<String> = emptyList()
) {
    // Backward-compatible aliases for legacy callers/tests
    val cityName: String get() = weatherCity
    val latitude: Double? get() = weatherLat
    val longitude: Double? get() = weatherLon
}

data class PairingStartResult(
    val deviceCode: String,
    val userCode: String,
    val qrUrl: String,
    val shortActivateUrl: String,
    val expiresAtMs: Long,
    val pollIntervalSec: Int
)

data class PairingPollResult(
    val status: String, // PENDING, APPROVED, EXPIRED, CONSUMED, INVALID
    val deviceId: String = "",
    val deviceToken: String = "",
    val email: String = "",
    val licenseToken: String = "",
    val initialConfig: InitialRemoteConfig? = null,
    val trialGranted: Boolean = true,
    val trialDenialReason: String? = null
)

data class EntitlementSyncResult(
    val serverTimeMs: Long = 0L,
    val licenseToken: String = "",
    val email: String = "",
    val supportShortUrl: String = "",
    val economy: EconomySummary? = null,
    val revoked: Boolean = false
)

data class RemotePlaylistEntry(
    val name: String,
    val m3uUrl: String,
    val epgUrl: String = ""
)

data class RemoteAddonEntry(
    val name: String,
    val manifestUrl: String,
    val enabled: Boolean = true
)

data class RemoteAccountConfig(
    val showWeather: Boolean = true,
    val weatherCity: String = "",
    val weatherLat: Double? = null,
    val weatherLon: Double? = null,
    val weatherAuto: Boolean = true,
    val wallpaperMode: String = "auto",
    val wallpaperId: String = "auto",
    val playlists: List<RemotePlaylistEntry> = emptyList(),
    val addons: List<RemoteAddonEntry> = emptyList()
)

data class RemoteDeviceWallpaperMeta(
    val mode: String = "inherit", // inherit | auto | fixed | custom
    val wallpaperId: String = "auto",
    val pendingTransferId: String? = null,
    val hasPendingImage: Boolean = false,
    val deliveredAt: String? = null,
    val updatedAt: String? = null
)

data class RemoteConfigResponse(
    val config: RemoteAccountConfig? = null,
    val updatedAt: String? = null,
    val deviceWallpaper: RemoteDeviceWallpaperMeta? = null,
    val remoteRules: com.wihub.tv.data.RemoteRules? = null,
    val revoked: Boolean = false
)

data class TelemetryBatchResult(
    val ok: Boolean = false,
    val accepted: Int = 0,
    val revoked: Boolean = false,
    val rateLimited: Boolean = false,
    val retryAfterSec: Int? = null
)

data class PendingWallpaperDownload(
    val transferId: String,
    val bytes: ByteArray,
    val mime: String
)

data class SyncWatchProgressRecord(
    val contentId: String,
    val mediaType: String,
    val title: String,
    val subtitle: String,
    val backdropUrl: String,
    val streamUrl: String,
    val positionMs: Long,
    val durationMs: Long,
    val logoUrl: String,
    val streamLabel: String,
    val completed: Boolean,
    val hiddenFromContinue: Boolean,
    val sourceManifestUrl: String,
    val updatedAtMs: Long,
    val deletedAtMs: Long
)

data class SyncLibraryItemRecord(
    val listType: String,
    val contentId: String,
    val mediaType: String,
    val name: String,
    val posterUrl: String,
    val backgroundUrl: String,
    val releaseInfo: String,
    val imdbRating: String,
    val description: String,
    val logoUrl: String,
    val sourceManifestUrl: String,
    val releasedAt: String,
    val savedAsUpcoming: Boolean,
    val addedAtMs: Long,
    val updatedAtMs: Long,
    val deletedAtMs: Long
)

data class MediaSyncResponse(
    val serverTimeMs: Long = 0L,
    val watchProgress: List<SyncWatchProgressRecord> = emptyList(),
    val libraryItems: List<SyncLibraryItemRecord> = emptyList(),
    val revoked: Boolean = false
)

data class BillingSnapshot(
    val state: AccessState,
    val email: String = "",
    val deviceId: String = "",
    val daysRemaining: Int = 0,
    val graceDaysRemaining: Int = 0,
    val showExpiryReminder: Boolean = false,
    val supportShortUrl: String = "",
    val economy: EconomySummary? = null,
    val lastSyncedAtMs: Long = 0L,
    val isOfflineExpired: Boolean = false
) {
    val isLinked: Boolean
        get() = state != AccessState.UNLINKED

    val isStreamingAllowed: Boolean
        get() = state == AccessState.TRIAL ||
            state == AccessState.ACTIVE ||
            state == AccessState.GRACE_PERIOD ||
            state == AccessState.EXEMPT

    val shouldShowGraceBanner: Boolean
        get() = state == AccessState.GRACE_PERIOD

    fun shortStatusBadge(): String = when (state) {
        AccessState.EXEMPT -> "Acesso vitalício"
        AccessState.TRIAL -> when {
            showExpiryReminder && daysRemaining <= 1 -> "Teste termina amanhã · Apoiar"
            showExpiryReminder -> "Teste · $daysRemaining dias · Apoiar"
            else -> "Teste grátis · $daysRemaining dias restantes"
        }
        AccessState.ACTIVE -> when {
            showExpiryReminder && daysRemaining <= 1 -> "Vence amanhã · Renovar apoio"
            showExpiryReminder -> "Vence em $daysRemaining dias · Renovar"
            else -> "Apoio ativo · $daysRemaining dias"
        }
        AccessState.GRACE_PERIOD -> {
            val plural = if (graceDaysRemaining == 1) "dia" else "dias"
            "Em carência · $graceDaysRemaining $plural · Apoiar"
        }
        AccessState.STREAMING_PAUSED -> if (isOfflineExpired) {
            "Conecte à internet para validar"
        } else {
            "Streaming pausado · Apoiar agora"
        }
        AccessState.UNLINKED -> "Conectar conta · 1 mês grátis"
    }

    companion object {
        fun unlinked(): BillingSnapshot = BillingSnapshot(state = AccessState.UNLINKED)
    }
}
