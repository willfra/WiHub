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
import { computeEntitlement, computeExtendedPaidUntil, DAY_MS } from "@/lib/entitlement";
import { verifyMercadoPagoWebhookSignature } from "@/lib/payments/mercadopago";
import { parseBrlToCents, validateSupportAmount } from "@/lib/payments/provider";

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
