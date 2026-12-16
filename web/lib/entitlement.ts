import { signLicensePayload } from "./crypto";
import { getAppBaseUrl, getSql } from "./db";
import { issueSupportHandoffToken } from "./auth";

export const TRIAL_DAYS = 30;
export const GRACE_DAYS = 7;
export const EXPIRY_REMINDER_DAYS = 3;
export const OFFLINE_TOLERANCE_HOURS = 72;
export const MAX_DEVICES_PER_USER = 3;
export const DAY_MS = 24 * 60 * 60 * 1000;

export type AccessState =
  | "EXEMPT"
  | "TRIAL"
  | "ACTIVE"
  | "GRACE_PERIOD"
  | "STREAMING_PAUSED";

export type TrialDenialReason = "account_used" | "device_used" | "already_active";

export interface PairingTrialDecision {
  trialGranted: boolean;
  trialDenialReason: TrialDenialReason | null;
}

/**
 * Pure decision rule for whether pairing a TV grants a new 30-day free trial
 * or explains clearly why no new trial was granted.
 */
export function evaluatePairingTrialOutcome(params: {
  isExempt: boolean;
  currentStatus: AccessState;
  trialUsed: boolean;
  deviceClaimedNow: boolean;
}): PairingTrialDecision {
  if (
    params.isExempt ||
    params.currentStatus === "EXEMPT" ||
    params.currentStatus === "ACTIVE" ||
    params.currentStatus === "TRIAL"
  ) {
    return { trialGranted: false, trialDenialReason: "already_active" };
  }

  if (params.trialUsed) {
    return { trialGranted: false, trialDenialReason: "account_used" };
  }

  if (params.deviceClaimedNow) {
    return { trialGranted: true, trialDenialReason: null };
  }

  return { trialGranted: false, trialDenialReason: "device_used" };
}

export interface EntitlementInput {
  isExempt: boolean;
  trialEndsAtMs: number | null;
  paidUntilMs: number | null;
}

export interface ComputedEntitlement {
  status: AccessState;
  activeUntilMs: number | null;
  graceEndsAtMs: number | null;
  daysRemaining: number;
  graceDaysRemaining: number;
  showExpiryReminder: boolean;
  streamingAllowed: boolean;
}

export interface SignedLicensePayload {
  v: 1;
  userId: string;
  email: string;
  deviceId: string;
  status: AccessState;
  isExempt: boolean;
  trialEndsAtMs: number;
  paidUntilMs: number;
  graceEndsAtMs: number;
  issuedAtMs: number;
  offlineValidUntilMs: number;
  supportShortUrl: string;
}

/**
 * Pure entitlement state machine:
 * - EXEMPT: always allowed (family / admin / lifetime accounts)
 * - ACTIVE / TRIAL: now <= effectiveUntil (max of trialEndsAt and paidUntil)
 * - GRACE_PERIOD: effectiveUntil < now <= effectiveUntil + 7 days (banner shown, streaming still allowed)
 * - STREAMING_PAUSED: now > graceEndsAt (or never had trial/payment) -> Page 1 Launcher stays free, Streaming paused
 */
export function computeEntitlement(
  input: EntitlementInput,
  nowMs: number = Date.now()
): ComputedEntitlement {
  if (input.isExempt) {
    return {
      status: "EXEMPT",
      activeUntilMs: null,
      graceEndsAtMs: null,
      daysRemaining: 9999,
      graceDaysRemaining: 0,
      showExpiryReminder: false,
      streamingAllowed: true,
    };
  }

  const trialMs = input.trialEndsAtMs ?? 0;
  const paidMs = input.paidUntilMs ?? 0;
  const effectiveUntilMs = Math.max(trialMs, paidMs);

  if (effectiveUntilMs <= 0) {
    return {
      status: "STREAMING_PAUSED",
      activeUntilMs: null,
      graceEndsAtMs: null,
      daysRemaining: 0,
      graceDaysRemaining: 0,
      showExpiryReminder: false,
      streamingAllowed: false,
    };
  }

  const graceEndsAtMs = effectiveUntilMs + GRACE_DAYS * DAY_MS;

  if (nowMs <= effectiveUntilMs) {
    const daysRem = Math.max(1, Math.ceil((effectiveUntilMs - nowMs) / DAY_MS));
    const isPaid = paidMs >= trialMs && paidMs >= nowMs;
    return {
      status: isPaid ? "ACTIVE" : "TRIAL",
      activeUntilMs: effectiveUntilMs,
      graceEndsAtMs,
      daysRemaining: daysRem,
      graceDaysRemaining: GRACE_DAYS,
      showExpiryReminder: daysRem <= EXPIRY_REMINDER_DAYS,
      streamingAllowed: true,
    };
  }

  if (nowMs <= graceEndsAtMs) {
    const graceRem = Math.max(1, Math.ceil((graceEndsAtMs - nowMs) / DAY_MS));
    return {
      status: "GRACE_PERIOD",
      activeUntilMs: effectiveUntilMs,
      graceEndsAtMs,
      daysRemaining: 0,
      graceDaysRemaining: graceRem,
      showExpiryReminder: true,
      streamingAllowed: true,
    };
  }

  return {
    status: "STREAMING_PAUSED",
    activeUntilMs: effectiveUntilMs,
    graceEndsAtMs,
    daysRemaining: 0,
    graceDaysRemaining: 0,
    showExpiryReminder: true,
    streamingAllowed: false,
  };
}

/**
 * Extends paid access fairly: if still active, stacks +daysToAdd onto current active expiration;
 * if already expired, starts +daysToAdd from nowMs.
 */
export function computeExtendedPaidUntil(
  currentPaidUntilMs: number | null,
  currentTrialEndsAtMs: number | null,
  nowMs: number = Date.now(),
  daysToAdd: number = 30
): number {
  const base = Math.max(nowMs, currentPaidUntilMs ?? 0, currentTrialEndsAtMs ?? 0);
  return base + daysToAdd * DAY_MS;
}

export async function getUserEntitlement(userId: string, nowMs: number = Date.now()) {
  const sql = getSql();
  const rows = await sql`
    SELECT u.id, u.email, u.name, u.is_exempt, u.trial_used,
           s.trial_ends_at, s.paid_until, s.auto_renew_enabled, s.mp_preapproval_amount_cents
    FROM users u
    LEFT JOIN subscriptions s ON s.user_id = u.id
    WHERE u.id = ${userId}
    LIMIT 1
  `;
  if (rows.length === 0) return null;
  const r = rows[0];
  const trialEndsAtMs = r.trial_ends_at ? new Date(r.trial_ends_at as string).getTime() : null;
  const paidUntilMs = r.paid_until ? new Date(r.paid_until as string).getTime() : null;
  const computed = computeEntitlement(
    {
      isExempt: Boolean(r.is_exempt),
      trialEndsAtMs,
      paidUntilMs,
    },
    nowMs
  );
  return {
    userId: r.id as string,
    email: r.email as string,
    name: (r.name as string) || "",
    isExempt: Boolean(r.is_exempt),
    trialUsed: Boolean(r.trial_used),
    trialEndsAtMs,
    paidUntilMs,
    autoRenewEnabled: Boolean(r.auto_renew_enabled),
    autoRenewAmountCents: r.mp_preapproval_amount_cents ? Number(r.mp_preapproval_amount_cents) : null,
    computed,
  };
}

export async function issueSignedLicenseForDevice(
  userId: string,
  deviceId: string,
  nowMs: number = Date.now()
): Promise<{ token: string; payload: SignedLicensePayload; computed: ComputedEntitlement } | null> {
  const info = await getUserEntitlement(userId, nowMs);
  if (!info) return null;

  const handoffToken = await issueSupportHandoffToken(userId);
  const supportShortUrl = `${getAppBaseUrl()}/apoiar?t=${handoffToken}`;

  const payload: SignedLicensePayload = {
    v: 1,
    userId: info.userId,
    email: info.email,
    deviceId,
    status: info.computed.status,
    isExempt: info.isExempt,
    trialEndsAtMs: info.trialEndsAtMs ?? 0,
    paidUntilMs: info.paidUntilMs ?? 0,
    graceEndsAtMs: info.computed.graceEndsAtMs ?? 0,
    issuedAtMs: nowMs,
    offlineValidUntilMs: nowMs + OFFLINE_TOLERANCE_HOURS * 60 * 60 * 1000,
    supportShortUrl,
  };

  const token = signLicensePayload(payload);
  return { token, payload, computed: info.computed };
}
