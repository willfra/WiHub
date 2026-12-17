import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { ensureOnboardingSchema, getSql } from "@/lib/db";
import { recordSubscriptionEvent } from "@/lib/auditEvents";
import { normalizeUserCode, randomTokenHex, sha256Hex } from "@/lib/crypto";
import {
  DAY_MS,
  evaluatePairingTrialOutcome,
  getUserEntitlement,
  MAX_DEVICES_PER_USER,
  TRIAL_DAYS,
} from "@/lib/entitlement";
import {
  getUserTvPreferences,
  hasAnyPreferenceField,
  mergeTvPreferences,
  resolveWeatherCoordinatesIfNeeded,
  type RawTvPreferencesInput,
  type TvPreferences,
  upsertUserTvPreferences,
} from "@/lib/preferences";

export async function POST(req: Request) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Faça login primeiro para ativar sua TV." }, { status: 401 });
    }

    const body = (await req.json()) as {
      userCode?: string;
      replaceDeviceId?: string;
      useSavedPreferences?: boolean;
      initialConfig?: RawTvPreferencesInput | null;
    };

    const code = normalizeUserCode(body.userCode ?? "");
    if (!/^WIH-\d{4}$/.test(code)) {
      return NextResponse.json({ error: "Código inválido. Use o formato WIH-1234." }, { status: 400 });
    }

    const sql = getSql();
    await ensureOnboardingSchema(sql);

    const pairRows = await sql`
      SELECT id, device_hash, device_name, app_version, status, expires_at
      FROM device_pairings
      WHERE user_code = ${code}
      ORDER BY created_at DESC
      LIMIT 1
    `;
    if (pairRows.length === 0) {
      return NextResponse.json({ error: "Código não encontrado. Gere um novo QR Code na TV." }, { status: 404 });
    }
    const pair = pairRows[0];
    if (pair.status !== "PENDING") {
      return NextResponse.json({ error: "Este código já foi utilizado ou expirou." }, { status: 409 });
    }
    if (new Date(pair.expires_at as string).getTime() < Date.now()) {
      await sql`UPDATE device_pairings SET status = 'EXPIRED' WHERE id = ${pair.id}`;
      return NextResponse.json({ error: "Código expirado. Gere um novo QR Code na TV." }, { status: 410 });
    }

    const deviceHash = pair.device_hash as string;
    const deviceName = (pair.device_name as string) || "Android TV";
    const appVersion = (pair.app_version as string) || "";

    // If user requested to unlink an older TV to free a slot, revoke it now
    if (body.replaceDeviceId) {
      await sql`
        UPDATE devices SET revoked_at = NOW()
        WHERE id = ${body.replaceDeviceId} AND user_id = ${user.id} AND revoked_at IS NULL
      `;
    }

    // Revoke any previous active record for this exact TV on this account (re-login / reinstall)
    await sql`
      UPDATE devices SET revoked_at = NOW()
      WHERE user_id = ${user.id} AND device_hash = ${deviceHash} AND revoked_at IS NULL
    `;

    // Enforce max 3 active TVs per account
    const activeDevices = await sql`
      SELECT id, device_name, last_seen_at, created_at
      FROM devices
      WHERE user_id = ${user.id} AND revoked_at IS NULL
      ORDER BY last_seen_at ASC
    `;
    if (activeDevices.length >= MAX_DEVICES_PER_USER) {
      return NextResponse.json(
        {
          error: `Você atingiu o limite de ${MAX_DEVICES_PER_USER} TVs conectadas. Desvincule uma TV antiga para conectar esta.`,
          code: "DEVICE_LIMIT_REACHED",
          maxDevices: MAX_DEVICES_PER_USER,
          devices: activeDevices,
        },
        { status: 409 }
      );
    }

    // Evaluate current entitlement BEFORE attempting to grant trial so already-active
    // accounts receive `already_active` instead of consuming a device claim or misreporting.
    const preEntitlement = await getUserEntitlement(user.id);
    const currentStatus = preEntitlement?.computed.status ?? "STREAMING_PAUSED";
    const isAlreadyActive =
      user.isExempt ||
      currentStatus === "EXEMPT" ||
      currentStatus === "ACTIVE" ||
      currentStatus === "TRIAL";

    // Anti-abuse 30-day free trial: only granted if NEITHER the account NOR the physical TV claimed trial before
    let deviceClaimedNow = false;
    if (!isAlreadyActive && !user.trialUsed) {
      const claimAttempt = await sql`
        INSERT INTO trial_device_claims (device_hash, first_user_id)
        VALUES (${deviceHash}, ${user.id})
        ON CONFLICT (device_hash) DO NOTHING
        RETURNING device_hash
      `;
      if (claimAttempt.length > 0) {
        const trialEndsIso = new Date(Date.now() + TRIAL_DAYS * DAY_MS).toISOString();
        await sql`UPDATE users SET trial_used = TRUE, updated_at = NOW() WHERE id = ${user.id}`;
        await sql`
          INSERT INTO subscriptions (user_id, trial_ends_at, updated_at)
          VALUES (${user.id}, ${trialEndsIso}, NOW())
          ON CONFLICT (user_id) DO UPDATE
          SET trial_ends_at = COALESCE(subscriptions.trial_ends_at, ${trialEndsIso}),
              updated_at = NOW()
        `;
        deviceClaimedNow = true;
      }
    }

    const trialDecision = evaluatePairingTrialOutcome({
      isExempt: user.isExempt,
      currentStatus,
      trialUsed: user.trialUsed,
      deviceClaimedNow,
    });

    const rawDeviceToken = randomTokenHex(32);
    const insertedDev = await sql`
      INSERT INTO devices (user_id, device_hash, device_name, app_version, token_hash)
      VALUES (${user.id}, ${deviceHash}, ${deviceName}, ${appVersion}, ${sha256Hex(rawDeviceToken)})
      RETURNING id
    `;
    const deviceId = insertedDev[0].id as string;

    // Load saved cloud preferences, merge with incoming wizard choices, geocode city if coords missing, and persist
    const existingSaved = await getUserTvPreferences(user.id);
    const savedConfig = existingSaved?.config ?? null;
    const incomingHasFields = hasAnyPreferenceField(body.initialConfig);

    let finalConfig: TvPreferences | null = null;
    if (incomingHasFields || body.useSavedPreferences || savedConfig) {
      const merged = mergeTvPreferences(savedConfig, body.initialConfig, {
        useSavedPreferences: Boolean(body.useSavedPreferences),
      });
      const resolved = await resolveWeatherCoordinatesIfNeeded(merged);
      if (incomingHasFields || !savedConfig) {
        finalConfig = await upsertUserTvPreferences(user.id, resolved);
      } else {
        finalConfig = resolved;
      }
    }

    await sql`
      UPDATE device_pairings
      SET status = 'APPROVED',
          approved_user_id = ${user.id},
          issued_device_id = ${deviceId},
          issued_device_token = ${rawDeviceToken},
          initial_config_json = ${finalConfig ? JSON.stringify(finalConfig) : null}::jsonb,
          trial_granted = ${trialDecision.trialGranted},
          trial_denial_reason = ${trialDecision.trialDenialReason}
      WHERE id = ${pair.id}
    `;

    const postEntitlement = await getUserEntitlement(user.id);

    if (trialDecision.trialGranted) {
      void recordSubscriptionEvent({
        userId: user.id,
        eventType: "trial_started",
        metadata: { deviceId, deviceName, appVersion },
      });
    } else if (
      trialDecision.trialDenialReason === "device_used" ||
      trialDecision.trialDenialReason === "account_used"
    ) {
      void recordSubscriptionEvent({
        userId: user.id,
        eventType: "trial_denied",
        metadata: {
          reason: trialDecision.trialDenialReason,
          deviceId,
          deviceName,
          appVersion,
        },
      });
    }

    return NextResponse.json({
      ok: true,
      deviceId,
      deviceName,
      trialGranted: trialDecision.trialGranted,
      trialDenialReason: trialDecision.trialDenialReason,
      entitlementStatus: postEntitlement?.computed.status ?? currentStatus,
      daysRemaining: postEntitlement?.computed.daysRemaining ?? 0,
      savedPreferences: finalConfig,
    });
  } catch (err) {
    console.error("[pair/approve]", err);
    return NextResponse.json({ error: "Erro ao aprovar ativação da TV." }, { status: 500 });
  }
}
