import { NextResponse } from "next/server";
import { ensureOnboardingSchema, getSql } from "@/lib/db";
import { issueSignedLicenseForDevice, type TrialDenialReason } from "@/lib/entitlement";
import { getUserTvPreferences, sanitizeTvPreferences } from "@/lib/preferences";

function parseTrialDenialReason(raw: unknown): TrialDenialReason | null {
  if (raw === "account_used" || raw === "device_used" || raw === "already_active") {
    return raw;
  }
  return null;
}

export async function GET(req: Request) {
  try {
    const { searchParams } = new URL(req.url);
    const deviceCode = (searchParams.get("deviceCode") ?? "").trim();
    if (deviceCode.length < 16) {
      return NextResponse.json({ status: "INVALID" }, { status: 400 });
    }

    const sql = getSql();
    await ensureOnboardingSchema(sql);

    const rows = await sql`
      SELECT id, status, approved_user_id, issued_device_id, issued_device_token,
             initial_config_json, trial_granted, trial_denial_reason, expires_at
      FROM device_pairings
      WHERE device_code = ${deviceCode}
      LIMIT 1
    `;
    if (rows.length === 0) {
      return NextResponse.json({ status: "EXPIRED" }, { status: 404 });
    }
    const row = rows[0];
    const expired = new Date(row.expires_at as string).getTime() < Date.now();
    if (row.status === "PENDING") {
      if (expired) {
        await sql`UPDATE device_pairings SET status = 'EXPIRED' WHERE id = ${row.id}`;
        return NextResponse.json({ status: "EXPIRED" });
      }
      return NextResponse.json({ status: "PENDING" });
    }

    const trialGranted = Boolean(row.trial_granted);
    const trialDenialReason = parseTrialDenialReason(row.trial_denial_reason);

    if (row.status === "CONSUMED") {
      return NextResponse.json({
        status: "CONSUMED",
        trialGranted,
        trialDenialReason,
      });
    }

    if (row.status !== "APPROVED" || !row.approved_user_id || !row.issued_device_id || !row.issued_device_token) {
      return NextResponse.json({ status: String(row.status) });
    }

    const userId = row.approved_user_id as string;
    const deviceId = row.issued_device_id as string;
    const deviceToken = row.issued_device_token as string;

    let initialConfig = row.initial_config_json
      ? sanitizeTvPreferences(row.initial_config_json)
      : null;

    if (!initialConfig) {
      const saved = await getUserTvPreferences(userId);
      initialConfig = saved?.config ?? null;
    }

    // Consume the pairing token so raw deviceToken is only transmitted once
    await sql`
      UPDATE device_pairings
      SET status = 'CONSUMED', issued_device_token = NULL
      WHERE id = ${row.id}
    `;

    const licensed = await issueSignedLicenseForDevice(userId, deviceId);
    if (!licensed) {
      return NextResponse.json({ status: "EXPIRED" }, { status: 404 });
    }

    return NextResponse.json({
      status: "APPROVED",
      deviceId,
      deviceToken,
      email: licensed.payload.email,
      licenseToken: licensed.token,
      entitlementStatus: licensed.computed.status,
      daysRemaining: licensed.computed.daysRemaining,
      trialGranted,
      trialDenialReason,
      initialConfig,
    });
  } catch (err) {
    console.error("[tv/pair/poll]", err);
    return NextResponse.json({ error: "Erro ao verificar pareamento." }, { status: 500 });
  }
}
