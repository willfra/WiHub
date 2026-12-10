import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { normalizeUserCode, randomTokenHex, sha256Hex } from "@/lib/crypto";
import { DAY_MS, MAX_DEVICES_PER_USER, TRIAL_DAYS } from "@/lib/entitlement";

export async function POST(req: Request) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Faça login primeiro para ativar sua TV." }, { status: 401 });
    }

    const body = (await req.json()) as {
      userCode?: string;
      replaceDeviceId?: string;
      initialConfig?: {
        cityName?: string;
        latitude?: number;
        longitude?: number;
        wallpaperId?: string;
        m3uUrl?: string;
        epgUrl?: string;
      };
    };

    const code = normalizeUserCode(body.userCode ?? "");
    if (!/^WIH-\d{4}$/.test(code)) {
      return NextResponse.json({ error: "Código inválido. Use o formato WIH-1234." }, { status: 400 });
    }

    const sql = getSql();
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

    // Anti-abuse 30-day free trial: only granted if NEITHER the account NOR the physical TV claimed trial before
    let trialGranted = false;
    if (!user.trialUsed && !user.isExempt) {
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
        trialGranted = true;
      }
    }

    const rawDeviceToken = randomTokenHex(32);
    const insertedDev = await sql`
      INSERT INTO devices (user_id, device_hash, device_name, app_version, token_hash)
      VALUES (${user.id}, ${deviceHash}, ${deviceName}, ${appVersion}, ${sha256Hex(rawDeviceToken)})
      RETURNING id
    `;
    const deviceId = insertedDev[0].id as string;

    // Sanitize optional initial setup config chosen on mobile
    const cfg = body.initialConfig;
    const cleanConfig = cfg
      ? {
          cityName: typeof cfg.cityName === "string" ? cfg.cityName.trim().slice(0, 60) : "",
          latitude: typeof cfg.latitude === "number" && Number.isFinite(cfg.latitude) ? cfg.latitude : null,
          longitude: typeof cfg.longitude === "number" && Number.isFinite(cfg.longitude) ? cfg.longitude : null,
          wallpaperId: typeof cfg.wallpaperId === "string" ? cfg.wallpaperId.trim().slice(0, 40) : "auto",
          m3uUrl: typeof cfg.m3uUrl === "string" && /^https?:\/\//i.test(cfg.m3uUrl.trim()) ? cfg.m3uUrl.trim().slice(0, 500) : "",
          epgUrl: typeof cfg.epgUrl === "string" && /^https?:\/\//i.test(cfg.epgUrl.trim()) ? cfg.epgUrl.trim().slice(0, 500) : "",
        }
      : null;

    await sql`
      UPDATE device_pairings
      SET status = 'APPROVED',
          approved_user_id = ${user.id},
          issued_device_id = ${deviceId},
          issued_device_token = ${rawDeviceToken},
          initial_config_json = ${cleanConfig ? JSON.stringify(cleanConfig) : null}::jsonb
      WHERE id = ${pair.id}
    `;

    return NextResponse.json({
      ok: true,
      deviceId,
      deviceName,
      trialGranted,
    });
  } catch (err) {
    console.error("[pair/approve]", err);
    return NextResponse.json({ error: "Erro ao aprovar ativação da TV." }, { status: 500 });
  }
}
