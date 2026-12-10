import { redirect } from "next/navigation";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { getUserEntitlement, MAX_DEVICES_PER_USER } from "@/lib/entitlement";
import { AccountClient } from "@/components/AccountClient";

const STATUS_LABELS: Record<string, string> = {
  EXEMPT: "Acesso Vitalício",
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

  const ent = await getUserEntitlement(user.id);
  const sql = getSql();
  const [devices, payments] = await Promise.all([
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
  ]);

  const status = ent?.computed.status ?? "STREAMING_PAUSED";
  return (
    <div className="mx-auto max-w-5xl px-5 py-8 sm:px-8">
      <AccountClient
        userEmail={user.email}
        statusLabel={STATUS_LABELS[status] || status}
        daysRemaining={ent?.computed.daysRemaining ?? 0}
        graceDaysRemaining={ent?.computed.graceDaysRemaining ?? 0}
        activeUntilIso={ent?.computed.activeUntilMs ? new Date(ent.computed.activeUntilMs).toISOString() : null}
        autoRenewEnabled={ent?.autoRenewEnabled ?? false}
        autoRenewAmountCents={ent?.autoRenewAmountCents ?? null}
        maxDevices={MAX_DEVICES_PER_USER}
        devices={devices.map((d) => ({
          id: String(d.id),
          device_name: String(d.device_name),
          app_version: String(d.app_version ?? ""),
          last_seen_at: String(d.last_seen_at),
        }))}
        payments={payments.map((p) => ({
          id: String(p.id),
          method: String(p.method),
          amount_cents: Number(p.amount_cents),
          status: String(p.status),
          days_granted: Number(p.days_granted),
          created_at: String(p.created_at),
        }))}
      />
    </div>
  );
}
