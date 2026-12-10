import { redirect } from "next/navigation";
import { consumeSupportHandoffToken, getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { buildEconomyReport } from "@/lib/economy";
import { getUserEntitlement } from "@/lib/entitlement";
import { isSandboxPaymentMode } from "@/lib/payments/mercadopago";
import { SupportClient } from "@/components/SupportClient";

const STATUS_LABELS: Record<string, string> = {
  EXEMPT: "Acesso Vitalício",
  TRIAL: "Mês grátis ativo",
  ACTIVE: "Apoiador ativo",
  GRACE_PERIOD: "Período de carência",
  STREAMING_PAUSED: "Apoio pendente",
};

export default async function ApoiarPage(props: { searchParams: Promise<{ t?: string }> }) {
  const sp = await props.searchParams;
  let user = await getSessionUser();
  if (!user && sp.t) {
    user = await consumeSupportHandoffToken(sp.t);
  }
  if (!user) {
    redirect("/entrar?next=/apoiar");
  }

  const ent = await getUserEntitlement(user.id);
  const sql = getSql();
  const usageRows = await sql`
    SELECT titles_watched_30d, minutes_watched_30d, live_sessions_30d
    FROM monthly_usage_snapshots
    WHERE user_id = ${user.id}
    LIMIT 1
  `;
  const usage = usageRows[0]
    ? {
        titlesWatched30d: Number(usageRows[0].titles_watched_30d ?? 0),
        minutesWatched30d: Number(usageRows[0].minutes_watched_30d ?? 0),
        liveSessions30d: Number(usageRows[0].live_sessions_30d ?? 0),
      }
    : { titlesWatched30d: 0, minutesWatched30d: 0, liveSessions30d: 0 };

  const status = ent?.computed.status ?? "STREAMING_PAUSED";
  return (
    <div className="mx-auto max-w-5xl px-5 py-8 sm:px-8">
      <SupportClient
        userEmail={user.email}
        statusLabel={STATUS_LABELS[status] || status}
        daysRemaining={ent?.computed.daysRemaining ?? 0}
        graceDaysRemaining={ent?.computed.graceDaysRemaining ?? 0}
        economy={buildEconomyReport(usage)}
        sandboxMode={isSandboxPaymentMode()}
        mpPublicKey={process.env.NEXT_PUBLIC_MERCADOPAGO_PUBLIC_KEY?.trim() || ""}
      />
    </div>
  );
}
