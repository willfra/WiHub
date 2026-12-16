import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { ensureCloudSyncSchema, getSql } from "@/lib/db";
import { getUserEntitlement, MAX_DEVICES_PER_USER } from "@/lib/entitlement";
import { DEFAULT_TV_PREFERENCES, getUserTvPreferences } from "@/lib/preferences";
import {
  defaultDeviceWallpaperMeta,
  getUserDevicesWallpaperMeta,
} from "@/lib/deviceWallpapers";
import { AccountClient } from "@/components/AccountClient";

const STATUS_LABELS: Record<string, string> = {
  EXEMPT: "Acesso vitalício",
  TRIAL: "Mês grátis ativo",
  ACTIVE: "Apoiador ativo",
  GRACE_PERIOD: "Período de carência",
  STREAMING_PAUSED: "Apoio pendente",
};

export default async function ContaPage() {
  const user = await getSessionUser();
  if (!user) {
    redirect("/entrar?next=/conta");
  }

  const sql = getSql();
  await ensureCloudSyncSchema(sql);

  const [ent, devices, payments, savedPrefs, wallpaperMap] = await Promise.all([
    getUserEntitlement(user.id),
    sql`
      SELECT id, device_name, app_version, last_seen_at
      FROM devices
      WHERE user_id = ${user.id} AND revoked_at IS NULL
      ORDER BY last_seen_at DESC
    `,
    sql`
      SELECT id, method, amount_cents, status, days_granted, created_at
      FROM payments
      WHERE user_id = ${user.id}
      ORDER BY created_at DESC
      LIMIT 20
    `,
    getUserTvPreferences(user.id),
    getUserDevicesWallpaperMeta(user.id),
  ]);

  const status = ent?.computed.status ?? "STREAMING_PAUSED";
  return (
    <AccountClient
      userEmail={user.email}
      statusLabel={STATUS_LABELS[status] || status}
      daysRemaining={ent?.computed.daysRemaining ?? 0}
      graceDaysRemaining={ent?.computed.graceDaysRemaining ?? 0}
      activeUntilIso={
        ent?.computed.activeUntilMs ? new Date(ent.computed.activeUntilMs).toISOString() : null
      }
      autoRenewEnabled={ent?.autoRenewEnabled ?? false}
      autoRenewAmountCents={ent?.autoRenewAmountCents ?? null}
      maxDevices={MAX_DEVICES_PER_USER}
      initialPreferences={savedPrefs?.config ?? DEFAULT_TV_PREFERENCES}
      devices={devices.map((d) => {
        const id = String(d.id);
        return {
          id,
          device_name: String(d.device_name),
          app_version: String(d.app_version ?? ""),
          last_seen_at: String(d.last_seen_at),
          wallpaper: wallpaperMap.get(id) ?? defaultDeviceWallpaperMeta(id),
        };
      })}
      payments={payments.map((p) => ({
        id: String(p.id),
        method: String(p.method),
        amount_cents: Number(p.amount_cents),
        status: String(p.status),
        days_granted: Number(p.days_granted),
        created_at: String(p.created_at),
      }))}
    />
  );
}
