import { NextResponse } from "next/server";
import { getSql } from "@/lib/db";
import { sha256Hex } from "@/lib/crypto";
import { buildEconomyReport } from "@/lib/economy";
import { issueSignedLicenseForDevice } from "@/lib/entitlement";

export async function POST(req: Request) {
  try {
    const authHeader = req.headers.get("authorization") ?? "";
    const rawToken = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
    if (rawToken.length < 16) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }

    const sql = getSql();
    const tokenHash = sha256Hex(rawToken);
    const devRows = await sql`
      SELECT id, user_id, revoked_at
      FROM devices
      WHERE token_hash = ${tokenHash}
      LIMIT 1
    `;
    if (devRows.length === 0) {
      return NextResponse.json({ error: "Dispositivo desconhecido.", code: "DEVICE_NOT_FOUND" }, { status: 401 });
    }
    const dev = devRows[0];
    if (dev.revoked_at) {
      return NextResponse.json({ error: "TV desvinculada da conta.", code: "DEVICE_REVOKED" }, { status: 401 });
    }

    const deviceId = dev.id as string;
    const userId = dev.user_id as string;

    const body = (await req.json().catch(() => ({}))) as {
      appVersion?: string;
      usage30d?: {
        titlesWatched30d?: number;
        minutesWatched30d?: number;
        liveSessions30d?: number;
      };
    };

    const appVersion = (body.appVersion ?? "").trim().slice(0, 24);
    await sql`
      UPDATE devices
      SET last_seen_at = NOW(),
          app_version = CASE WHEN ${appVersion} <> '' THEN ${appVersion} ELSE app_version END
      WHERE id = ${deviceId}
    `;

    let titles30d = 0;
    let minutes30d = 0;
    let live30d = 0;

    if (body.usage30d) {
      titles30d = Math.max(0, Math.min(10000, Math.floor(Number(body.usage30d.titlesWatched30d ?? 0))));
      minutes30d = Math.max(0, Math.min(100000, Math.floor(Number(body.usage30d.minutesWatched30d ?? 0))));
      live30d = Math.max(0, Math.min(10000, Math.floor(Number(body.usage30d.liveSessions30d ?? 0))));
      await sql`
        INSERT INTO monthly_usage_snapshots (user_id, titles_watched_30d, minutes_watched_30d, live_sessions_30d, updated_at)
        VALUES (${userId}, ${titles30d}, ${minutes30d}, ${live30d}, NOW())
        ON CONFLICT (user_id) DO UPDATE
        SET titles_watched_30d = GREATEST(monthly_usage_snapshots.titles_watched_30d, EXCLUDED.titles_watched_30d),
            minutes_watched_30d = GREATEST(monthly_usage_snapshots.minutes_watched_30d, EXCLUDED.minutes_watched_30d),
            live_sessions_30d = GREATEST(monthly_usage_snapshots.live_sessions_30d, EXCLUDED.live_sessions_30d),
            updated_at = NOW()
      `;
    } else {
      const snap = await sql`
        SELECT titles_watched_30d, minutes_watched_30d, live_sessions_30d
        FROM monthly_usage_snapshots WHERE user_id = ${userId} LIMIT 1
      `;
      if (snap.length > 0) {
        titles30d = Number(snap[0].titles_watched_30d ?? 0);
        minutes30d = Number(snap[0].minutes_watched_30d ?? 0);
        live30d = Number(snap[0].live_sessions_30d ?? 0);
      }
    }

    const licensed = await issueSignedLicenseForDevice(userId, deviceId);
    if (!licensed) {
      return NextResponse.json({ error: "Conta não encontrada." }, { status: 404 });
    }

    const economy = buildEconomyReport({
      titlesWatched30d: titles30d,
      minutesWatched30d: minutes30d,
      liveSessions30d: live30d,
    });

    return NextResponse.json({
      serverTimeMs: licensed.payload.issuedAtMs,
      licenseToken: licensed.token,
      status: licensed.computed.status,
      daysRemaining: licensed.computed.daysRemaining,
      graceDaysRemaining: licensed.computed.graceDaysRemaining,
      streamingAllowed: licensed.computed.streamingAllowed,
      showExpiryReminder: licensed.computed.showExpiryReminder,
      supportShortUrl: licensed.payload.supportShortUrl,
      email: licensed.payload.email,
      economy,
    });
  } catch (err) {
    console.error("[tv/entitlement]", err);
    return NextResponse.json({ error: "Erro ao validar licença." }, { status: 500 });
  }
}
