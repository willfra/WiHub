import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { ensureCloudSyncSchema, getSql } from "@/lib/db";
import { buildEconomyReport } from "@/lib/economy";
import { getUserEntitlement, MAX_DEVICES_PER_USER } from "@/lib/entitlement";
import { isSandboxPaymentMode } from "@/lib/payments/mercadopago";
import { sanitizeTvPreferences } from "@/lib/preferences";
import {
  defaultDeviceWallpaperMeta,
  getUserDevicesWallpaperMeta,
} from "@/lib/deviceWallpapers";

export async function GET() {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const sql = getSql();
    await ensureCloudSyncSchema(sql);

    const ent = await getUserEntitlement(user.id);
    if (!ent) {
      return NextResponse.json({ error: "Conta não encontrada." }, { status: 404 });
    }

    const [devices, payments, usageRows, prefRows, wallpaperMap] = await Promise.all([
      sql`
        SELECT id, device_name, app_version, last_seen_at, created_at
        FROM devices
        WHERE user_id = ${user.id} AND revoked_at IS NULL
        ORDER BY last_seen_at DESC
      `,
      sql`
        SELECT id, method, amount_cents, status, days_granted, created_at, granted_at
        FROM payments
        WHERE user_id = ${user.id}
        ORDER BY created_at DESC
        LIMIT 20
      `,
      sql`
        SELECT titles_watched_30d, minutes_watched_30d, live_sessions_30d
        FROM monthly_usage_snapshots
        WHERE user_id = ${user.id}
        LIMIT 1
      `,
      sql`
        SELECT config_json, updated_at
        FROM user_tv_preferences
        WHERE user_id = ${user.id}
        LIMIT 1
      `,
      getUserDevicesWallpaperMeta(user.id),
    ]);

    const usage = usageRows[0]
      ? {
          titlesWatched30d: Number(usageRows[0].titles_watched_30d ?? 0),
          minutesWatched30d: Number(usageRows[0].minutes_watched_30d ?? 0),
          liveSessions30d: Number(usageRows[0].live_sessions_30d ?? 0),
        }
      : { titlesWatched30d: 0, minutesWatched30d: 0, liveSessions30d: 0 };

    const savedPreferences = prefRows[0] ? sanitizeTvPreferences(prefRows[0].config_json) : null;
    const savedPreferencesUpdatedAt = prefRows[0]?.updated_at ? String(prefRows[0].updated_at) : null;

    return NextResponse.json({
      user: {
        id: ent.userId,
        email: ent.email,
        name: ent.name,
        isExempt: ent.isExempt,
      },
      subscription: {
        status: ent.computed.status,
        activeUntilMs: ent.computed.activeUntilMs,
        graceEndsAtMs: ent.computed.graceEndsAtMs,
        daysRemaining: ent.computed.daysRemaining,
        graceDaysRemaining: ent.computed.graceDaysRemaining,
        streamingAllowed: ent.computed.streamingAllowed,
        autoRenewEnabled: ent.autoRenewEnabled,
        autoRenewAmountCents: ent.autoRenewAmountCents,
      },
      economy: buildEconomyReport(usage),
      maxDevices: MAX_DEVICES_PER_USER,
      devices: devices.map((d) => ({
        ...d,
        wallpaper: wallpaperMap.get(String(d.id)) ?? defaultDeviceWallpaperMeta(String(d.id)),
      })),
      payments,
      savedPreferences,
      savedPreferencesUpdatedAt,
      sandboxMode: isSandboxPaymentMode(),
      mpPublicKey: process.env.NEXT_PUBLIC_MERCADOPAGO_PUBLIC_KEY?.trim() || "",
    });
  } catch (err) {
    console.error("[account/summary]", err);
    return NextResponse.json({ error: "Erro ao carregar conta." }, { status: 500 });
  }
}
