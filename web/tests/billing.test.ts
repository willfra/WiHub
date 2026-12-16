import crypto from "crypto";
import { describe, expect, it } from "vitest";
import {
  hashPassword,
  normalizeUserCode,
  signLicensePayload,
  verifyLicenseSignature,
  verifyPassword,
} from "@/lib/crypto";
import { buildEconomyReport } from "@/lib/economy";
import {
  computeEntitlement,
  computeExtendedPaidUntil,
  DAY_MS,
  evaluatePairingTrialOutcome,
} from "@/lib/entitlement";
import {
  mergeTvPreferences,
  resolveWeatherCoordinatesIfNeeded,
  sanitizeTvPreferences,
} from "@/lib/preferences";
import { ALL_FIXED_WALLPAPERS } from "@/lib/wallpapers";
import { verifyMercadoPagoWebhookSignature } from "@/lib/payments/mercadopago";
import { parseBrlToCents, validateSupportAmount } from "@/lib/payments/provider";
import {
  resolveLwwRecord,
  sanitizeLibraryBatch,
  sanitizeWatchProgressBatch,
} from "@/lib/mediaSync";
import {
  MAX_CUSTOM_WALLPAPER_BYTES,
  validateCustomWallpaperUpload,
} from "@/lib/deviceWallpapers";

describe("WiHub Entitlement State Machine", () => {
  const baseNow = Date.UTC(2026, 11, 10, 12, 0, 0);

  it("grants EXEMPT unlimited access", () => {
    const res = computeEntitlement({ isExempt: true, trialEndsAtMs: null, paidUntilMs: null }, baseNow);
    expect(res.status).toBe("EXEMPT");
    expect(res.streamingAllowed).toBe(true);
    expect(res.showExpiryReminder).toBe(false);
  });

  it("walks through TRIAL -> expiry reminder -> 7-day GRACE_PERIOD -> STREAMING_PAUSED", () => {
    const trialEnds = baseNow + 30 * DAY_MS;

    const day1 = computeEntitlement({ isExempt: false, trialEndsAtMs: trialEnds, paidUntilMs: null }, baseNow);
    expect(day1.status).toBe("TRIAL");
    expect(day1.daysRemaining).toBe(30);
    expect(day1.showExpiryReminder).toBe(false);
    expect(day1.streamingAllowed).toBe(true);

    const day28 = computeEntitlement(
      { isExempt: false, trialEndsAtMs: trialEnds, paidUntilMs: null },
      trialEnds - 2 * DAY_MS
    );
    expect(day28.status).toBe("TRIAL");
    expect(day28.daysRemaining).toBe(2);
    expect(day28.showExpiryReminder).toBe(true);

    // Day +3 after expiration -> GRACE_PERIOD, streaming still allowed!
    const graceDay3 = computeEntitlement(
      { isExempt: false, trialEndsAtMs: trialEnds, paidUntilMs: null },
      trialEnds + 3 * DAY_MS
    );
    expect(graceDay3.status).toBe("GRACE_PERIOD");
    expect(graceDay3.graceDaysRemaining).toBe(4);
    expect(graceDay3.streamingAllowed).toBe(true);

    // Day +8 after expiration -> STREAMING_PAUSED (Page 1 Launcher stays free)
    const day8 = computeEntitlement(
      { isExempt: false, trialEndsAtMs: trialEnds, paidUntilMs: null },
      trialEnds + 8 * DAY_MS
    );
    expect(day8.status).toBe("STREAMING_PAUSED");
    expect(day8.streamingAllowed).toBe(false);
  });

  it("stacks +30 days fairly when renewing early and starts from now when expired", () => {
    const activeUntil = baseNow + 5 * DAY_MS;
    const earlyExtended = computeExtendedPaidUntil(activeUntil, null, baseNow, 30);
    expect(earlyExtended).toBe(baseNow + 35 * DAY_MS);

    const expiredUntil = baseNow - 10 * DAY_MS;
    const lateExtended = computeExtendedPaidUntil(expiredUntil, null, baseNow, 30);
    expect(lateExtended).toBe(baseNow + 30 * DAY_MS);
  });
});

describe("ECDSA P-256 Offline License Signing & Verification", () => {
  it("verifies valid signed payload and rejects tampered tokens or wrong keys", () => {
    const { privateKey, publicKey } = crypto.generateKeyPairSync("ec", { namedCurve: "prime256v1" });
    const privPem = privateKey.export({ type: "pkcs8", format: "pem" }).toString();
    const pubDerB64 = publicKey.export({ type: "spki", format: "der" }).toString("base64");

    const payload = { v: 1, userId: "u1", status: "ACTIVE", paidUntilMs: 9999999999999 };
    const token = signLicensePayload(payload, privPem);

    const verified = verifyLicenseSignature(token, pubDerB64);
    expect(verified).not.toBeNull();
    expect(verified?.userId).toBe("u1");
    expect(verified?.status).toBe("ACTIVE");

    // Tamper with payload
    const [p, sig] = token.split(".");
    const tampered = `${p.slice(0, -2)}AA.${sig}`;
    expect(verifyLicenseSignature(tampered, pubDerB64)).toBeNull();

    // Wrong key
    const other = crypto.generateKeyPairSync("ec", { namedCurve: "prime256v1" });
    const wrongPubB64 = other.publicKey.export({ type: "spki", format: "der" }).toString("base64");
    expect(verifyLicenseSignature(token, wrongPubB64)).toBeNull();
  });
});

describe("Pay-What-You-Want Payments, Economy & Mercado Pago Webhook", () => {
  it("validates BRL parsing, R$ 1 minimum and R$ 5 card recurring floor", () => {
    expect(parseBrlToCents("1")).toBe(100);
    expect(parseBrlToCents("1,00")).toBe(100);
    expect(parseBrlToCents("R$ 12,50")).toBe(1250);
    expect(parseBrlToCents("abc")).toBeNull();

    expect(validateSupportAmount(99, false)).not.toBeNull();
    expect(validateSupportAmount(100, false)).toBeNull();
    expect(validateSupportAmount(499, true)).not.toBeNull();
    expect(validateSupportAmount(500, true)).toBeNull();
  });

  it("builds honest savings report from monthly usage without fixed price pressure", () => {
    const report = buildEconomyReport({
      titlesWatched30d: 14,
      minutesWatched30d: 1350,
      liveSessions30d: 6,
    });
    expect(report.hoursFormatted).toBe("22h 30min");
    expect(report.estimatedMarketMinBrl).toBeGreaterThanOrEqual(200);
    expect(report.headline).toContain("14 título(s)");
    expect(report.supportCallout).toContain("R$ 1,00");
  });

  it("verifies Mercado Pago HMAC x-signature header accurately", () => {
    const secret = "whsec_test_123";
    const dataId = "987654321";
    const reqId = "req-abc";
    const ts = "1733800000";
    const manifest = `id:${dataId};request-id:${reqId};ts:${ts};`;
    const v1 = crypto.createHmac("sha256", secret).update(manifest, "utf8").digest("hex");

    expect(
      verifyMercadoPagoWebhookSignature({
        signatureHeader: `ts=${ts},v1=${v1}`,
        requestIdHeader: reqId,
        dataId,
        secret,
      })
    ).toBe(true);

    expect(
      verifyMercadoPagoWebhookSignature({
        signatureHeader: `ts=${ts},v1=${"0".repeat(64)}`,
        requestIdHeader: reqId,
        dataId,
        secret,
      })
    ).toBe(false);
  });

  it("normalizes TV pairing codes flexibly", () => {
    expect(normalizeUserCode("4829")).toBe("WIH-4829");
    expect(normalizeUserCode("wih4829")).toBe("WIH-4829");
    expect(normalizeUserCode(" WIH-4829 ")).toBe("WIH-4829");
  });

  it("hashes and verifies user passwords safely with per-user random salt", () => {
    const hashA = hashPassword("MinhaSenhaForte123!");
    const hashB = hashPassword("MinhaSenhaForte123!");

    expect(hashA).not.toBe(hashB);
    expect(hashA.startsWith("scrypt$")).toBe(true);
    expect(verifyPassword("MinhaSenhaForte123!", hashA)).toBe(true);
    expect(verifyPassword("MinhaSenhaForte123!", hashB)).toBe(true);
    expect(verifyPassword("SenhaErrada123!", hashA)).toBe(false);
    expect(verifyPassword("", hashA)).toBe(false);
    expect(verifyPassword("MinhaSenhaForte123!", null)).toBe(false);
    expect(verifyPassword("MinhaSenhaForte123!", "invalid-format")).toBe(false);
  });
});

describe("Onboarding Cloud Preferences & Sanitization", () => {
  it("sanitizes all canonical fields, clamps uiScalePercent (85..120), filters URLs and keeps legacy aliases", () => {
    const rawAddons = Array.from({ length: 14 }, (_, i) => `https://addon${i}.example.com/manifest.json`);
    rawAddons.unshift("javascript:alert(1)", "ftp://invalid.example.com/x", "HTTPS://ADDON0.EXAMPLE.COM/manifest.json");

    const clean = sanitizeTvPreferences({
      weatherCity: "  Cascavel  ",
      weatherLat: -24.9555,
      weatherLon: -53.4552,
      weatherAuto: false,
      wallpaperMode: "fixed",
      wallpaperId: "night_ginkgo",
      uiScalePercent: 145,
      m3uUrl: "https://iptv.example.com/lista.m3u",
      m3uName: "  Minha TV Casa  ",
      epgUrl: "ftp://bad.example.com/epg.xml",
      addonUrls: rawAddons,
    });

    expect(clean.weatherCity).toBe("Cascavel");
    expect(clean.weatherLat).toBe(-24.9555);
    expect(clean.weatherLon).toBe(-53.4552);
    expect(clean.cityName).toBe("Cascavel");
    expect(clean.latitude).toBe(-24.9555);
    expect(clean.longitude).toBe(-53.4552);
    expect(clean.weatherAuto).toBe(false);
    expect(clean.wallpaperMode).toBe("fixed");
    expect(clean.wallpaperId).toBe("night_ginkgo");
    expect(clean.uiScalePercent).toBe(120);
    expect(clean.m3uUrl).toBe("https://iptv.example.com/lista.m3u");
    expect(clean.m3uName).toBe("Minha TV Casa");
    expect(clean.epgUrl).toBe("");
    expect(clean.addonUrls).toHaveLength(10);
    expect(clean.addonUrls[0]).toBe("HTTPS://ADDON0.EXAMPLE.COM/manifest.json");
    expect(clean.addonUrls.some((u) => u.startsWith("javascript:") || u.startsWith("ftp:"))).toBe(false);

    // Lower clamp + invalid wallpaper fallback + weatherAuto clearing
    const clampedLow = sanitizeTvPreferences({
      weatherCity: "Curitiba",
      weatherLat: -25.42,
      weatherLon: -49.27,
      weatherAuto: true,
      wallpaperId: "non_existent_wallpaper",
      uiScalePercent: 50,
    });
    expect(clampedLow.weatherAuto).toBe(true);
    expect(clampedLow.weatherCity).toBe("");
    expect(clampedLow.weatherLat).toBeNull();
    expect(clampedLow.weatherLon).toBeNull();
    expect(clampedLow.wallpaperMode).toBe("auto");
    expect(clampedLow.wallpaperId).toBe("auto");
    expect(clampedLow.uiScalePercent).toBe(85);
  });

  it("accepts all 19 WallpaperCatalog IDs and legacy cityName/latitude/longitude keys", () => {
    expect(ALL_FIXED_WALLPAPERS).toHaveLength(19);
    for (const w of ALL_FIXED_WALLPAPERS) {
      const p = sanitizeTvPreferences({ wallpaperId: w.id });
      expect(p.wallpaperId).toBe(w.id);
      expect(p.wallpaperMode).toBe("fixed");
    }

    const legacy = sanitizeTvPreferences({
      cityName: "Curitiba",
      latitude: -25.4284,
      longitude: -49.2733,
      wallpaperId: "day_ribbon_aqua",
    });
    expect(legacy.weatherAuto).toBe(false);
    expect(legacy.weatherCity).toBe("Curitiba");
    expect(legacy.weatherLat).toBe(-25.4284);
    expect(legacy.weatherLon).toBe(-49.2733);
    expect(legacy.wallpaperMode).toBe("fixed");
  });

  it("geocodes missing lat/lon via Open-Meteo and falls back silently without fake coords", async () => {
    const missingCoords = sanitizeTvPreferences({
      weatherCity: "Cascavel",
      weatherAuto: false,
    });
    expect(missingCoords.weatherLat).toBeNull();
    expect(missingCoords.weatherLon).toBeNull();

    const okFetch = (async () =>
      new Response(
        JSON.stringify({
          results: [{ name: "Cascavel", latitude: -24.9555, longitude: -53.4552 }],
        }),
        { status: 200, headers: { "Content-Type": "application/json" } }
      )) as unknown as typeof fetch;

    const resolved = await resolveWeatherCoordinatesIfNeeded(missingCoords, okFetch);
    expect(resolved.weatherLat).toBe(-24.9555);
    expect(resolved.weatherLon).toBe(-53.4552);
    expect(resolved.latitude).toBe(-24.9555);
    expect(resolved.longitude).toBe(-53.4552);

    const failFetch = (async () => {
      throw new Error("network timeout");
    }) as unknown as typeof fetch;
    const failed = await resolveWeatherCoordinatesIfNeeded(missingCoords, failFetch);
    expect(failed.weatherLat).toBeNull();
    expect(failed.weatherLon).toBeNull();
  });

  it("merges saved cloud preferences safely with useSavedPreferences and clears stale coords on city change", () => {
    const saved = sanitizeTvPreferences({
      weatherCity: "Curitiba",
      weatherLat: -25.4284,
      weatherLon: -49.2733,
      weatherAuto: false,
      wallpaperId: "night_spiral",
      uiScalePercent: 110,
      m3uUrl: "https://iptv.example.com/mine.m3u",
      m3uName: "Casa",
      epgUrl: "https://iptv.example.com/epg.xml",
      addonUrls: ["https://addon.example.com/manifest.json"],
    });

    // Empty payload + useSavedPreferences preserves everything
    const restored = mergeTvPreferences(
      saved,
      { weatherCity: "", m3uUrl: "", addonUrls: [] },
      { useSavedPreferences: true }
    );
    expect(restored.weatherCity).toBe("Curitiba");
    expect(restored.weatherLat).toBe(-25.4284);
    expect(restored.wallpaperId).toBe("night_spiral");
    expect(restored.uiScalePercent).toBe(110);
    expect(restored.m3uUrl).toBe("https://iptv.example.com/mine.m3u");
    expect(restored.addonUrls).toEqual(["https://addon.example.com/manifest.json"]);

    // Changing city without coords clears old Curitiba coords so geocoder can resolve Floripa
    const cityChanged = mergeTvPreferences(saved, { weatherCity: "Florianópolis" });
    expect(cityChanged.weatherCity).toBe("Florianópolis");
    expect(cityChanged.weatherLat).toBeNull();
    expect(cityChanged.weatherLon).toBeNull();
    expect(cityChanged.wallpaperId).toBe("night_spiral");
    expect(cityChanged.uiScalePercent).toBe(110);

    // Explicitly clearing M3U without useSavedPreferences clears it
    const clearedM3u = mergeTvPreferences(saved, { m3uUrl: "", addonUrls: [] });
    expect(clearedM3u.m3uUrl).toBe("");
    expect(clearedM3u.m3uName).toBe("");
    expect(clearedM3u.addonUrls).toEqual([]);
  });
});

describe("Pairing Trial Grant & Denial Reasons", () => {
  it("returns trialGranted=true only for fresh account + fresh device", () => {
    expect(
      evaluatePairingTrialOutcome({
        isExempt: false,
        currentStatus: "STREAMING_PAUSED",
        trialUsed: false,
        deviceClaimedNow: true,
      })
    ).toEqual({ trialGranted: true, trialDenialReason: null });
  });

  it("reports account_used, device_used and already_active accurately", () => {
    expect(
      evaluatePairingTrialOutcome({
        isExempt: false,
        currentStatus: "STREAMING_PAUSED",
        trialUsed: true,
        deviceClaimedNow: false,
      })
    ).toEqual({ trialGranted: false, trialDenialReason: "account_used" });

    expect(
      evaluatePairingTrialOutcome({
        isExempt: false,
        currentStatus: "STREAMING_PAUSED",
        trialUsed: false,
        deviceClaimedNow: false,
      })
    ).toEqual({ trialGranted: false, trialDenialReason: "device_used" });

    expect(
      evaluatePairingTrialOutcome({
        isExempt: false,
        currentStatus: "ACTIVE",
        trialUsed: true,
        deviceClaimedNow: false,
      })
    ).toEqual({ trialGranted: false, trialDenialReason: "already_active" });

    expect(
      evaluatePairingTrialOutcome({
        isExempt: false,
        currentStatus: "TRIAL",
        trialUsed: true,
        deviceClaimedNow: false,
      })
    ).toEqual({ trialGranted: false, trialDenialReason: "already_active" });

    expect(
      evaluatePairingTrialOutcome({
        isExempt: true,
        currentStatus: "EXEMPT",
        trialUsed: false,
        deviceClaimedNow: false,
      })
    ).toEqual({ trialGranted: false, trialDenialReason: "already_active" });
  });
});

describe("Cloud Media Sync (LWW + Tombstones) & Ephemeral Device Wallpapers", () => {
  it("sanitizes playlists[] and addons[] with showWeather while preserving legacy aliases", () => {
    const clean = sanitizeTvPreferences({
      showWeather: false,
      playlists: [
        { name: "Lista Sala", m3uUrl: "https://iptv.example.com/a.m3u", epgUrl: "https://iptv.example.com/a.xml" },
        { name: "Duplicada", m3uUrl: "HTTPS://IPTV.EXAMPLE.COM/A.M3U", epgUrl: "" },
        { name: "Lista 2", m3uUrl: "https://iptv.example.com/b.m3u8", epgUrl: "" },
        { name: "Invalida", m3uUrl: "ftp://bad.example.com/c.m3u", epgUrl: "" },
      ],
      addons: [
        { name: "Fenix", manifestUrl: "https://fenix.example.com/manifest.json", enabled: true },
        { name: "Desativado", manifestUrl: "https://off.example.com/manifest.json", enabled: false },
      ],
    });

    expect(clean.showWeather).toBe(false);
    expect(clean.playlists).toHaveLength(2);
    expect(clean.m3uUrl).toBe("https://iptv.example.com/a.m3u");
    expect(clean.m3uName).toBe("Lista Sala");
    expect(clean.epgUrl).toBe("https://iptv.example.com/a.xml");
    expect(clean.addons).toHaveLength(2);
    expect(clean.addonUrls).toEqual(["https://fenix.example.com/manifest.json"]);
  });

  it("sanitizes watch progress and library batches and resolves LWW deterministically", () => {
    const watch = sanitizeWatchProgressBatch([
      { contentId: "tt12345", mediaType: "movie", title: "Antigo", positionMs: 1000, updatedAtMs: 100 },
      { contentId: "tt12345", mediaType: "movie", title: "Novo", positionMs: 5000, completed: true, updatedAtMs: 200 },
      { contentId: "", mediaType: "movie", title: "Inválido", updatedAtMs: 300 },
    ]);
    expect(watch).toHaveLength(1);
    expect(watch[0].title).toBe("Novo");
    expect(watch[0].completed).toBe(true);

    const lib = sanitizeLibraryBatch([
      { listType: "favorite", contentId: "tt12345", mediaType: "movie", name: "Filme A", updatedAtMs: 100 },
      { listType: "invalid_list", contentId: "tt999", mediaType: "movie", name: "Ignorar", updatedAtMs: 200 },
      { listType: "watch_later", contentId: "tt54321", mediaType: "series", name: "Série B", deletedAtMs: 500, updatedAtMs: 500 },
    ]);
    expect(lib).toHaveLength(2);
    expect(lib[1].deletedAtMs).toBe(500);

    const existing = { id: "a", updatedAtMs: 500, completed: true };
    const staleIncoming = { id: "a", updatedAtMs: 400, completed: false };
    const newerIncoming = { id: "a", updatedAtMs: 600, completed: false };
    expect(resolveLwwRecord(existing, staleIncoming).completed).toBe(true);
    expect(resolveLwwRecord(existing, newerIncoming).completed).toBe(false);
  });

  it("validates custom wallpaper upload MIME and size bounds", () => {
    const valid = validateCustomWallpaperUpload(Buffer.alloc(2048, 1), "image/webp");
    expect(valid.ok).toBe(true);

    const badMime = validateCustomWallpaperUpload(Buffer.alloc(2048, 1), "image/svg+xml");
    expect(badMime.ok).toBe(false);

    const tooSmall = validateCustomWallpaperUpload(Buffer.alloc(10, 1), "image/jpeg");
    expect(tooSmall.ok).toBe(false);

    const tooLarge = validateCustomWallpaperUpload(Buffer.alloc(MAX_CUSTOM_WALLPAPER_BYTES + 1, 1), "image/jpeg");
    expect(tooLarge.ok).toBe(false);
  });
});
