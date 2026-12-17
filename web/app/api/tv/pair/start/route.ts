import { NextResponse } from "next/server";
import { getAppBaseUrl, getSql } from "@/lib/db";
import { generateUserPairingCode, randomTokenHex } from "@/lib/crypto";

const PAIR_TTL_MINUTES = 10;

export async function POST(req: Request) {
  try {
    const body = (await req.json()) as {
      deviceHash?: string;
      deviceName?: string;
      appVersion?: string;
    };
    const deviceHash = (body.deviceHash ?? "").trim().toLowerCase();
    if (!/^[a-f0-9]{16,128}$/.test(deviceHash)) {
      return NextResponse.json({ error: "Identificador do dispositivo inválido." }, { status: 400 });
    }
    const deviceName = (body.deviceName ?? "Android TV").trim().slice(0, 60) || "Android TV";
    const appVersion = (body.appVersion ?? "").trim().slice(0, 24);

    const sql = getSql();
    // Mark expired pairings as EXPIRED (preserving 60d funnel & trial-denial history)
    // and purge only records older than 60 days.
    await sql`
      UPDATE device_pairings
      SET status = 'EXPIRED', issued_device_token = NULL
      WHERE status = 'PENDING' AND expires_at < NOW()
    `;
    void sql`
      DELETE FROM device_pairings
      WHERE created_at < NOW() - INTERVAL '60 days'
    `.catch(() => {});

    const deviceCode = randomTokenHex(24);
    let userCode = generateUserPairingCode();
    const expiresAt = new Date(Date.now() + PAIR_TTL_MINUTES * 60 * 1000);

    // Retry once on user_code collision
    for (let attempt = 0; attempt < 4; attempt++) {
      try {
        await sql`
          INSERT INTO device_pairings (device_code, user_code, device_hash, device_name, app_version, expires_at)
          VALUES (${deviceCode}, ${userCode}, ${deviceHash}, ${deviceName}, ${appVersion}, ${expiresAt.toISOString()})
        `;
        break;
      } catch {
        userCode = generateUserPairingCode();
      }
    }

    const baseUrl = getAppBaseUrl();
    const qrUrl = `${baseUrl}/ativar?code=${encodeURIComponent(userCode)}`;

    return NextResponse.json({
      deviceCode,
      userCode,
      qrUrl,
      shortActivateUrl: `${baseUrl.replace(/^https?:\/\//, "")}/ativar`,
      expiresAtMs: expiresAt.getTime(),
      pollIntervalSec: 3,
    });
  } catch (err) {
    console.error("[tv/pair/start]", err);
    return NextResponse.json({ error: "Não foi possível iniciar o pareamento." }, { status: 500 });
  }
}
