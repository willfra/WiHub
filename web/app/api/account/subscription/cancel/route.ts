import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { paymentProvider } from "@/lib/payments/mercadopago";
import { recordOperationalEvent, recordSubscriptionEvent } from "@/lib/auditEvents";

export async function POST(req: Request) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const body = (await req.json().catch(() => ({}))) as { reason?: string };
    const cancelReason = typeof body.reason === "string" ? body.reason.trim().slice(0, 240) : "";

    const sql = getSql();
    const rows = await sql`
      SELECT mp_preapproval_id, mp_preapproval_amount_cents, auto_renew_enabled, paid_until
      FROM subscriptions
      WHERE user_id = ${user.id}
      LIMIT 1
    `;
    const preapprovalId = (rows[0]?.mp_preapproval_id as string | null) ?? null;
    const prevAmountCents = rows[0]?.mp_preapproval_amount_cents
      ? Number(rows[0].mp_preapproval_amount_cents)
      : null;
    const paidUntil = (rows[0]?.paid_until as string | null) ?? null;

    if (preapprovalId) {
      try {
        await paymentProvider.cancelRecurring(preapprovalId);
      } catch (mpErr) {
        void recordOperationalEvent({
          category: "payment_api",
          severity: "error",
          code: "mp_cancel_recurring_failed",
          message: mpErr instanceof Error ? mpErr.message : "Failed to cancel recurring subscription",
          metadata: { preapprovalId },
        });
        throw mpErr;
      }
    }

    await sql`
      UPDATE subscriptions
      SET auto_renew_enabled = FALSE,
          mp_preapproval_id = NULL,
          mp_preapproval_amount_cents = NULL,
          updated_at = NOW()
      WHERE user_id = ${user.id}
    `;

    void recordSubscriptionEvent({
      userId: user.id,
      eventType: "recurring_cancelled",
      method: "card_recurring",
      amountCents: prevAmountCents,
      metadata: {
        preapprovalId,
        paidUntil,
        reason: cancelReason || null,
      },
    });

    return NextResponse.json({ ok: true });
  } catch (err) {
    console.error("[account/subscription/cancel]", err);
    return NextResponse.json({ error: "Erro ao cancelar renovação automática." }, { status: 500 });
  }
}
