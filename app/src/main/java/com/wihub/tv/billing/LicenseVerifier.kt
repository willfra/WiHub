package com.wihub.tv.billing

import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import kotlin.math.ceil

/**
 * Pure JVM + Android API 26+ verifier for WiHub's ECDSA P-256 (`SHA256withECDSA`) signed offline licenses.
 *
 * Uses `java.util.Base64` and `java.security.*` exclusively so the exact same cryptographic path
 * runs both on Android TV devices (minSdk 26) and inside fast JVM unit tests.
 */
object LicenseVerifier {

    const val DAY_MS = 24L * 60L * 60L * 1000L
    const val GRACE_DAYS = 7
    const val EXPIRY_REMINDER_DAYS = 3
    const val CLOCK_ROLLBACK_THRESHOLD_MS = 5L * 60L * 1000L // 5 min tolerance for NTP drift

    data class ClockRollbackDetection(
        val rollbackDeltaMs: Long,
        val referenceSource: String
    ) {
        val rollbackMinutes: Int
            get() = (rollbackDeltaMs / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Pure JVM-testable clock-rollback detector.
     * Returns a [ClockRollbackDetection] whenever local wall-clock [nowMs] is behind the highest
     * known server timestamp (`max(lastVerifiedServerTimeMs, issuedAtMs)`) by more than [thresholdMs].
     */
    fun detectClockRollback(
        nowMs: Long,
        lastVerifiedServerTimeMs: Long,
        issuedAtMs: Long,
        thresholdMs: Long = CLOCK_ROLLBACK_THRESHOLD_MS
    ): ClockRollbackDetection? {
        val refTime = maxOf(lastVerifiedServerTimeMs, issuedAtMs)
        if (refTime <= 0L) return null
        val delta = refTime - nowMs
        if (delta <= thresholdMs) return null
        val source = if (lastVerifiedServerTimeMs >= issuedAtMs) "server_time" else "issued_at"
        return ClockRollbackDetection(
            rollbackDeltaMs = delta,
            referenceSource = source
        )
    }

    /**
     * Verifies the ECDSA P-256 DER signature of `<base64url(json)>.<base64url(derSig)>`
     * against the SPKI DER public key and parses the [LicensePayload] if authentic.
     */
    fun verifyAndParse(
        token: String,
        publicKeyDerB64: String = BillingConfig.LICENSE_PUBLIC_KEY_DER_B64
    ): LicensePayload? {
        val trimmed = token.trim()
        val dotIndex = trimmed.indexOf('.')
        if (dotIndex <= 0 || dotIndex >= trimmed.length - 1) return null
        if (trimmed.indexOf('.', dotIndex + 1) != -1) return null

        val payloadB64 = trimmed.substring(0, dotIndex)
        val sigB64 = trimmed.substring(dotIndex + 1)

        return runCatching {
            val keyBytes = Base64.getDecoder().decode(publicKeyDerB64.trim())
            val keySpec = X509EncodedKeySpec(keyBytes)
            val publicKey = KeyFactory.getInstance("EC").generatePublic(keySpec)

            val signatureBytes = Base64.getUrlDecoder().decode(sigB64)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(payloadB64.toByteArray(Charsets.UTF_8))
            if (!verifier.verify(signatureBytes)) {
                return null
            }

            val jsonRaw = String(Base64.getUrlDecoder().decode(payloadB64), Charsets.UTF_8)
            val obj = JSONObject(jsonRaw)
            val version = obj.optInt("v", 0)
            if (version != 1) return null

            val userId = obj.optString("userId").trim()
            val deviceId = obj.optString("deviceId").trim()
            if (userId.isEmpty() || deviceId.isEmpty()) return null

            LicensePayload(
                version = version,
                userId = userId,
                email = obj.optString("email").trim(),
                deviceId = deviceId,
                serverStatus = AccessState.fromWire(obj.optString("status")),
                isExempt = obj.optBoolean("isExempt", false),
                trialEndsAtMs = obj.optLong("trialEndsAtMs", 0L),
                paidUntilMs = obj.optLong("paidUntilMs", 0L),
                graceEndsAtMs = obj.optLong("graceEndsAtMs", 0L),
                issuedAtMs = obj.optLong("issuedAtMs", 0L),
                offlineValidUntilMs = obj.optLong("offlineValidUntilMs", 0L),
                supportShortUrl = obj.optString("supportShortUrl").trim()
            )
        }.getOrNull()
    }

    /**
     * Evaluates a verified [LicensePayload] at [nowMs] using monotonic clock protection:
     * `effectiveNow = max(nowMs, lastVerifiedServerTimeMs, payload.issuedAtMs)`.
     *
     * Mirrors `computeEntitlement` from `web/lib/entitlement.ts`, adding the 72h offline token check.
     */
    fun evaluatePayload(
        payload: LicensePayload,
        nowMs: Long,
        lastVerifiedServerTimeMs: Long = 0L,
        economy: EconomySummary? = null,
        lastSyncedAtMs: Long = payload.issuedAtMs
    ): BillingSnapshot {
        if (payload.isExempt || payload.serverStatus == AccessState.EXEMPT) {
            return BillingSnapshot(
                state = AccessState.EXEMPT,
                email = payload.email,
                deviceId = payload.deviceId,
                daysRemaining = 9999,
                graceDaysRemaining = 0,
                showExpiryReminder = false,
                supportShortUrl = payload.supportShortUrl,
                economy = economy,
                lastSyncedAtMs = lastSyncedAtMs,
                isOfflineExpired = false
            )
        }

        // Prevent clock rollback attacks by taking the maximum of local wall clock and known server timestamps.
        val effectiveNow = maxOf(nowMs, lastVerifiedServerTimeMs, payload.issuedAtMs)

        // Enforce 72h offline license validity so revoked devices cannot run indefinitely offline.
        if (payload.offlineValidUntilMs > 0L && effectiveNow > payload.offlineValidUntilMs) {
            return BillingSnapshot(
                state = AccessState.STREAMING_PAUSED,
                email = payload.email,
                deviceId = payload.deviceId,
                daysRemaining = 0,
                graceDaysRemaining = 0,
                showExpiryReminder = true,
                supportShortUrl = payload.supportShortUrl,
                economy = economy,
                lastSyncedAtMs = lastSyncedAtMs,
                isOfflineExpired = true
            )
        }

        val effectiveUntilMs = maxOf(payload.trialEndsAtMs, payload.paidUntilMs)
        if (effectiveUntilMs <= 0L) {
            return BillingSnapshot(
                state = AccessState.STREAMING_PAUSED,
                email = payload.email,
                deviceId = payload.deviceId,
                daysRemaining = 0,
                graceDaysRemaining = 0,
                showExpiryReminder = false,
                supportShortUrl = payload.supportShortUrl,
                economy = economy,
                lastSyncedAtMs = lastSyncedAtMs,
                isOfflineExpired = false
            )
        }

        val graceEndsAtMs = if (payload.graceEndsAtMs > 0L) {
            payload.graceEndsAtMs
        } else {
            effectiveUntilMs + GRACE_DAYS * DAY_MS
        }

        if (effectiveNow <= effectiveUntilMs) {
            val daysRem = ceil((effectiveUntilMs - effectiveNow).toDouble() / DAY_MS.toDouble())
                .toInt()
                .coerceAtLeast(1)
            val isPaid = payload.paidUntilMs >= payload.trialEndsAtMs && payload.paidUntilMs >= effectiveNow
            return BillingSnapshot(
                state = if (isPaid) AccessState.ACTIVE else AccessState.TRIAL,
                email = payload.email,
                deviceId = payload.deviceId,
                daysRemaining = daysRem,
                graceDaysRemaining = GRACE_DAYS,
                showExpiryReminder = daysRem <= EXPIRY_REMINDER_DAYS,
                supportShortUrl = payload.supportShortUrl,
                economy = economy,
                lastSyncedAtMs = lastSyncedAtMs,
                isOfflineExpired = false
            )
        }

        if (effectiveNow <= graceEndsAtMs) {
            val graceRem = ceil((graceEndsAtMs - effectiveNow).toDouble() / DAY_MS.toDouble())
                .toInt()
                .coerceAtLeast(1)
            return BillingSnapshot(
                state = AccessState.GRACE_PERIOD,
                email = payload.email,
                deviceId = payload.deviceId,
                daysRemaining = 0,
                graceDaysRemaining = graceRem,
                showExpiryReminder = true,
                supportShortUrl = payload.supportShortUrl,
                economy = economy,
                lastSyncedAtMs = lastSyncedAtMs,
                isOfflineExpired = false
            )
        }

        return BillingSnapshot(
            state = AccessState.STREAMING_PAUSED,
            email = payload.email,
            deviceId = payload.deviceId,
            daysRemaining = 0,
            graceDaysRemaining = 0,
            showExpiryReminder = true,
            supportShortUrl = payload.supportShortUrl,
            economy = economy,
            lastSyncedAtMs = lastSyncedAtMs,
            isOfflineExpired = false
        )
    }
}
