package com.wihub.tv

import com.wihub.tv.billing.AccessState
import com.wihub.tv.billing.AccountSessionStore
import com.wihub.tv.billing.BillingConfig
import com.wihub.tv.billing.BillingManager
import com.wihub.tv.billing.EconomySummary
import com.wihub.tv.billing.FirstRunLinkPolicy
import com.wihub.tv.billing.InitialRemoteConfig
import com.wihub.tv.billing.LicensePayload
import com.wihub.tv.billing.LicenseVerifier
import com.wihub.tv.billing.MonthlyUsageStats
import com.wihub.tv.billing.WiHubAccountClient
import com.wihub.tv.data.WiHubConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class BillingAndLicenseTests {

    private fun generateEcKeyPair(): KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        return kpg.generateKeyPair()
    }

    private fun signPayload(json: JSONObject, kp: KeyPair): String {
        val payloadB64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(json.toString().toByteArray(Charsets.UTF_8))
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(kp.private)
        signer.update(payloadB64.toByteArray(Charsets.UTF_8))
        val sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign())
        return "$payloadB64.$sigB64"
    }

    private fun samplePayloadJson(
        nowMs: Long,
        status: String = "TRIAL",
        isExempt: Boolean = false,
        trialEndsAtMs: Long = nowMs + 20L * LicenseVerifier.DAY_MS,
        paidUntilMs: Long = 0L,
        graceEndsAtMs: Long = nowMs + 27L * LicenseVerifier.DAY_MS,
        offlineValidUntilMs: Long = nowMs + 72L * 3600L * 1000L
    ): JSONObject = JSONObject().apply {
        put("v", 1)
        put("userId", "user-123")
        put("email", "teste@wihub.app")
        put("deviceId", "dev-abc")
        put("status", status)
        put("isExempt", isExempt)
        put("trialEndsAtMs", trialEndsAtMs)
        put("paidUntilMs", paidUntilMs)
        put("graceEndsAtMs", graceEndsAtMs)
        put("issuedAtMs", nowMs)
        put("offlineValidUntilMs", offlineValidUntilMs)
        put("supportShortUrl", "https://wihub.vercel.app/apoiar?t=tok123")
    }

    @Test
    fun embeddedProductionPublicKeyIsValidEcP256Spki() {
        val keyBytes = Base64.getDecoder().decode(BillingConfig.LICENSE_PUBLIC_KEY_DER_B64)
        val pubKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes))
        assertEquals("EC", pubKey.algorithm)
    }

    @Test
    fun ecdsaSignVerifyRoundTripAndTamperRejection() {
        val kp = generateEcKeyPair()
        val otherKp = generateEcKeyPair()
        val pubB64 = Base64.getEncoder().encodeToString(kp.public.encoded)
        val otherPubB64 = Base64.getEncoder().encodeToString(otherKp.public.encoded)

        val now = 1_780_000_000_000L
        val json = samplePayloadJson(now)
        val token = signPayload(json, kp)

        val parsed = LicenseVerifier.verifyAndParse(token, pubB64)
        assertNotNull(parsed)
        assertEquals("user-123", parsed!!.userId)
        assertEquals("teste@wihub.app", parsed.email)
        assertEquals("dev-abc", parsed.deviceId)
        assertEquals(AccessState.TRIAL, parsed.serverStatus)
        assertEquals("https://wihub.vercel.app/apoiar?t=tok123", parsed.supportShortUrl)

        // Tampering with payload must fail signature check
        val tamperedJson = samplePayloadJson(now, isExempt = true)
        val tamperedPayloadB64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(tamperedJson.toString().toByteArray(Charsets.UTF_8))
        val originalSig = token.substringAfter(".")
        assertNull(LicenseVerifier.verifyAndParse("$tamperedPayloadB64.$originalSig", pubB64))

        // Wrong public key must fail signature check
        assertNull(LicenseVerifier.verifyAndParse(token, otherPubB64))

        // Malformed tokens must fail cleanly
        assertNull(LicenseVerifier.verifyAndParse("invalid-no-dot", pubB64))
        assertNull(LicenseVerifier.verifyAndParse("a.b.c", pubB64))
    }

    @Test
    fun lifecycleTransitionsTrialReminderGraceAndStreamingPaused() {
        val t0 = 1_780_000_000_000L
        val day = LicenseVerifier.DAY_MS
        val trialEnd = t0 + 30L * day
        val graceEnd = trialEnd + 7L * day

        fun makePayload(issuedAt: Long) = LicensePayload(
            version = 1,
            userId = "u1",
            email = "a@b.com",
            deviceId = "d1",
            serverStatus = AccessState.TRIAL,
            isExempt = false,
            trialEndsAtMs = trialEnd,
            paidUntilMs = 0L,
            graceEndsAtMs = graceEnd,
            issuedAtMs = issuedAt,
            offlineValidUntilMs = issuedAt + 72L * 3600L * 1000L,
            supportShortUrl = "https://wihub.vercel.app/apoiar?t=abc"
        )

        // Day 10: TRIAL active, no expiry reminder yet
        val d10 = t0 + 10L * day
        val snap10 = LicenseVerifier.evaluatePayload(makePayload(d10), nowMs = d10)
        assertEquals(AccessState.TRIAL, snap10.state)
        assertEquals(20, snap10.daysRemaining)
        assertTrue(snap10.isStreamingAllowed)
        assertFalse(snap10.showExpiryReminder)
        assertFalse(snap10.shouldShowGraceBanner)

        // Day 28 (2 days left): TRIAL active + reminder triggered
        val d28 = t0 + 28L * day
        val snap28 = LicenseVerifier.evaluatePayload(makePayload(d28), nowMs = d28)
        assertEquals(AccessState.TRIAL, snap28.state)
        assertEquals(2, snap28.daysRemaining)
        assertTrue(snap28.isStreamingAllowed)
        assertTrue(snap28.showExpiryReminder)
        assertFalse(snap28.shouldShowGraceBanner)

        // Day 32 (+2 days past expiry): GRACE_PERIOD with banner, streaming still allowed
        val d32 = t0 + 32L * day
        val snap32 = LicenseVerifier.evaluatePayload(makePayload(d32), nowMs = d32)
        assertEquals(AccessState.GRACE_PERIOD, snap32.state)
        assertEquals(5, snap32.graceDaysRemaining)
        assertTrue(snap32.isStreamingAllowed)
        assertTrue(snap32.shouldShowGraceBanner)

        // Day 38 (+8 days past expiry): STREAMING_PAUSED (Page 1 Launcher still free)
        val d38 = t0 + 38L * day
        val snap38 = LicenseVerifier.evaluatePayload(makePayload(d38), nowMs = d38)
        assertEquals(AccessState.STREAMING_PAUSED, snap38.state)
        assertFalse(snap38.isStreamingAllowed)
        assertFalse(snap38.shouldShowGraceBanner)
    }

    @Test
    fun monotonicClockRollbackProtectionBlocksTimeCheat() {
        val t0 = 1_780_000_000_000L
        val day = LicenseVerifier.DAY_MS
        val expiredPayload = LicensePayload(
            version = 1,
            userId = "u1",
            email = "a@b.com",
            deviceId = "d1",
            serverStatus = AccessState.STREAMING_PAUSED,
            isExempt = false,
            trialEndsAtMs = t0 + 30L * day,
            paidUntilMs = 0L,
            graceEndsAtMs = t0 + 37L * day,
            issuedAtMs = t0 + 38L * day,
            offlineValidUntilMs = t0 + 41L * day,
            supportShortUrl = ""
        )

        // User rewinds TV clock back to day 5, but server timestamp is already day 38
        val cheatedWallClock = t0 + 5L * day
        val snap = LicenseVerifier.evaluatePayload(
            payload = expiredPayload,
            nowMs = cheatedWallClock,
            lastVerifiedServerTimeMs = t0 + 39L * day
        )
        assertEquals(AccessState.STREAMING_PAUSED, snap.state)
        assertFalse(snap.isStreamingAllowed)
    }

    @Test
    fun offline72hToleranceAndExemptBypass() {
        val t0 = 1_780_000_000_000L
        val day = LicenseVerifier.DAY_MS
        val activePayload = LicensePayload(
            version = 1,
            userId = "u1",
            email = "a@b.com",
            deviceId = "d1",
            serverStatus = AccessState.ACTIVE,
            isExempt = false,
            trialEndsAtMs = t0,
            paidUntilMs = t0 + 30L * day,
            graceEndsAtMs = t0 + 37L * day,
            issuedAtMs = t0,
            offlineValidUntilMs = t0 + 72L * 3600L * 1000L,
            supportShortUrl = ""
        )

        // At 48h offline: still ACTIVE
        val snap48 = LicenseVerifier.evaluatePayload(activePayload, nowMs = t0 + 48L * 3600L * 1000L)
        assertEquals(AccessState.ACTIVE, snap48.state)
        assertTrue(snap48.isStreamingAllowed)
        assertFalse(snap48.isOfflineExpired)

        // At 73h offline: requires online revalidation
        val snap73 = LicenseVerifier.evaluatePayload(activePayload, nowMs = t0 + 73L * 3600L * 1000L)
        assertEquals(AccessState.STREAMING_PAUSED, snap73.state)
        assertFalse(snap73.isStreamingAllowed)
        assertTrue(snap73.isOfflineExpired)

        // EXEMPT account remains unlocked even 200 days offline
        val exemptPayload = activePayload.copy(isExempt = true, serverStatus = AccessState.EXEMPT)
        val snapExempt = LicenseVerifier.evaluatePayload(exemptPayload, nowMs = t0 + 200L * day)
        assertEquals(AccessState.EXEMPT, snapExempt.state)
        assertTrue(snapExempt.isStreamingAllowed)
        assertFalse(snapExempt.isOfflineExpired)
    }

    @Test
    fun apiJsonParsersHandlePairingAndEntitlementPayloads() {
        val startJson = """
            {
              "deviceCode": "abcdef1234567890",
              "userCode": "WIH-4829",
              "qrUrl": "https://wihub.vercel.app/ativar?code=WIH-4829",
              "shortActivateUrl": "wihub.vercel.app/ativar",
              "expiresAtMs": 1780000600000,
              "pollIntervalSec": 3
            }
        """.trimIndent()
        val started = WiHubAccountClient.parsePairingStartJson(startJson)
        assertNotNull(started)
        assertEquals("WIH-4829", started!!.userCode)
        assertEquals(3, started.pollIntervalSec)

        val pollJson = """
            {
              "status": "APPROVED",
              "deviceId": "dev-9",
              "deviceToken": "tok-secret-999999999",
              "email": "familia@wihub.app",
              "licenseToken": "aaa.bbb",
              "initialConfig": {
                "cityName": "Curitiba",
                "latitude": -25.4284,
                "longitude": -49.2733,
                "wallpaperId": "night_coast",
                "m3uUrl": "https://example.com/list.m3u",
                "epgUrl": ""
              }
            }
        """.trimIndent()
        val polled = WiHubAccountClient.parsePairingPollJson(pollJson)
        assertNotNull(polled)
        assertEquals("APPROVED", polled!!.status)
        assertEquals("Curitiba", polled.initialConfig?.cityName)
        assertEquals("night_coast", polled.initialConfig?.wallpaperId)
        assertEquals("https://example.com/list.m3u", polled.initialConfig?.m3uUrl)

        val entJson = """
            {
              "serverTimeMs": 1780000000000,
              "licenseToken": "p.s",
              "email": "familia@wihub.app",
              "supportShortUrl": "https://wihub.vercel.app/apoiar?t=xyz",
              "economy": {
                "titlesWatched30d": 14,
                "minutesWatched30d": 1240,
                "hoursFormatted": "20h 40min",
                "liveSessions30d": 9,
                "estimatedMarketMinBrl": 210,
                "estimatedMarketMaxBrl": 320,
                "headline": "Nos últimos 30 dias você assistiu 14 título(s) (20h 40min) no WiHub.",
                "comparisonLine": "Entre R$ 210 e R$ 320 por mês.",
                "supportCallout": "Qualquer valor a partir de R$ 1,00."
              }
            }
        """.trimIndent()
        val ent = WiHubAccountClient.parseEntitlementJson(entJson)
        assertNotNull(ent)
        assertEquals(14, ent!!.economy?.titlesWatched30d)
        assertEquals(320, ent.economy?.estimatedMarketMaxBrl)
    }

    @Test
    fun economyFallbackAndSha256HexAreAccurate() {
        val eco = EconomySummary.fromUsage(
            MonthlyUsageStats(titlesWatched30d = 10, minutesWatched30d = 930, liveSessions30d = 4)
        )
        assertEquals("15h 30min", eco.hoursFormatted)
        assertEquals(210, eco.estimatedMarketMinBrl)
        assertEquals(320, eco.estimatedMarketMaxBrl)
        assertTrue(eco.headline.contains("10 título(s)"))
        assertTrue(eco.supportCallout.contains("R$ 1,00"))

        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AccountSessionStore.sha256Hex("abc")
        )
    }

    @Test
    fun firstRunLinkPolicyShowsOnboardingUntilLinkedOrDeferredInProcess() {
        assertTrue(
            FirstRunLinkPolicy.shouldShowOnboardingOnBoot(
                hasLinkedAccount = false,
                deferredThisProcess = false
            )
        )
        assertFalse(
            FirstRunLinkPolicy.shouldShowOnboardingOnBoot(
                hasLinkedAccount = false,
                deferredThisProcess = true
            )
        )
        assertFalse(
            FirstRunLinkPolicy.shouldShowOnboardingOnBoot(
                hasLinkedAccount = true,
                deferredThisProcess = false
            )
        )
        assertFalse(
            FirstRunLinkPolicy.shouldShowOnboardingOnBoot(
                hasLinkedAccount = true,
                deferredThisProcess = true
            )
        )
    }

    @Test
    fun parsePairingPollJsonSupportsExpandedInitialConfigAndTrialDenial() {
        val expandedJson = """
            {
              "status": "APPROVED",
              "deviceId": "dev-42",
              "deviceToken": "tok-secret-4242424242",
              "email": "usuario@wihub.app",
              "licenseToken": "payload.sig",
              "trialGranted": false,
              "trialDenialReason": "device_used",
              "initialConfig": {
                "weatherCity": "Belo Horizonte",
                "weatherLat": -19.9167,
                "weatherLon": -43.9345,
                "weatherAuto": false,
                "wallpaperMode": "fixed",
                "wallpaperId": "night_lencois",
                "uiScalePercent": 110,
                "m3uUrl": "https://iptv.example.com/br.m3u",
                "m3uName": "Lista Sala",
                "epgUrl": "https://iptv.example.com/epg.xml",
                "addonUrls": [
                  "https://addon1.example.com/manifest.json",
                  "https://addon2.example.com/manifest.json",
                  "https://addon1.example.com/manifest.json"
                ]
              }
            }
        """.trimIndent()

        val parsed = BillingManager.parsePairingPollJson(expandedJson)
        assertNotNull(parsed)
        assertEquals("APPROVED", parsed!!.status)
        assertFalse(parsed.trialGranted)
        assertEquals("device_used", parsed.trialDenialReason)

        val cfg = parsed.initialConfig
        assertNotNull(cfg)
        assertEquals("Belo Horizonte", cfg!!.weatherCity)
        assertEquals("Belo Horizonte", cfg.cityName)
        assertEquals(-19.9167, cfg.weatherLat!!, 0.0001)
        assertEquals(-43.9345, cfg.weatherLon!!, 0.0001)
        assertEquals(false, cfg.weatherAuto)
        assertEquals("fixed", cfg.wallpaperMode)
        assertEquals("night_lencois", cfg.wallpaperId)
        assertEquals(110, cfg.uiScalePercent)
        assertEquals("https://iptv.example.com/br.m3u", cfg.m3uUrl)
        assertEquals("Lista Sala", cfg.m3uName)
        assertEquals("https://iptv.example.com/epg.xml", cfg.epgUrl)
        assertEquals(
            listOf(
                "https://addon1.example.com/manifest.json",
                "https://addon2.example.com/manifest.json"
            ),
            cfg.addonUrls
        )
    }

    @Test
    fun mergeInitialRemoteConfigValidatesCoordsClampsScaleAndDeduplicatesSources() {
        val base = WiHubConfig()

        // 1. City without valid lat/lon must NOT overwrite São Paulo coordinates
        val invalidCityRes = BillingManager.mergeInitialRemoteConfig(
            current = base,
            remote = InitialRemoteConfig(
                weatherCity = "Manaus",
                weatherLat = null,
                weatherLon = null,
                uiScalePercent = 60 // below 85 -> clamps to 85
            )
        )
        assertTrue(invalidCityRes.changed)
        assertEquals("São Paulo", invalidCityRes.config.cityName)
        assertEquals(-23.5505, invalidCityRes.config.latitude, 0.0001)
        assertEquals(-46.6333, invalidCityRes.config.longitude, 0.0001)
        assertEquals(85, invalidCityRes.config.uiScalePercent)
        assertFalse(invalidCityRes.shouldSyncIptv)

        // 2. Full valid config applies city+coords, wallpaperMode=auto, clamped scale, M3U+EPG and unique addons
        val existingAddonUrl = base.addons.first().manifestUrl
        val fullRes = BillingManager.mergeInitialRemoteConfig(
            current = base,
            remote = InitialRemoteConfig(
                weatherCity = "Florianópolis",
                weatherLat = -27.5954,
                weatherLon = -48.5480,
                weatherAuto = true,
                wallpaperMode = "auto",
                wallpaperId = "night_coast",
                uiScalePercent = 145, // above 120 -> clamps to 120
                m3uUrl = "https://tv.example.com/custom.m3u",
                m3uName = "Minha IPTV Casa",
                epgUrl = "https://tv.example.com/epg.xml",
                addonUrls = listOf(
                    existingAddonUrl,
                    "https://custom-addon.example.org/manifest.json",
                    "ftp://invalid-scheme.example.org/manifest.json"
                )
            )
        )
        assertTrue(fullRes.changed)
        assertTrue(fullRes.shouldSyncIptv)
        assertEquals("Florianópolis", fullRes.config.cityName)
        assertEquals(-27.5954, fullRes.config.latitude, 0.0001)
        assertEquals(-48.5480, fullRes.config.longitude, 0.0001)
        assertTrue(fullRes.config.autoLocation)
        assertEquals("auto", fullRes.config.wallpaperId)
        assertEquals(120, fullRes.config.uiScalePercent)
        assertEquals("Minha IPTV Casa", fullRes.config.playlists.first().name)
        assertEquals("https://tv.example.com/custom.m3u", fullRes.config.playlists.first().m3uUrl)
        assertEquals("https://tv.example.com/epg.xml", fullRes.config.playlists.first().epgUrl)
        assertEquals(base.addons.size + 1, fullRes.config.addons.size)
        assertEquals("https://custom-addon.example.org/manifest.json", fullRes.config.addons.last().manifestUrl)
    }
}
