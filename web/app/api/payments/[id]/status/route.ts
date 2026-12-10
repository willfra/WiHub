import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { grantPaymentIfNotGranted } from "@/lib/payments/grant";
import { isSandboxPaymentMode, paymentProvider } from "@/lib/payments/mercadopago";

export async function GET(_req: Request, context: { params: Promise<{ id: string }> }) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const { id } = await context.params;
    const sql = getSql();
    const rows = await sql`
      SELECT id, provider_payment_id, status, amount_cents, granted_at, raw_metadata
      FROM payments
      WHERE id = ${id} AND user_id = ${user.id}
      LIMIT 1
    `;
    if (rows.length === 0) {
      return NextResponse.json({ error: "Pagamento não encontrado." }, { status: 404 });
    }
    const row = rows[0];
    let status = String(row.status);
    const meta = (row.raw_metadata ?? {}) as { isSandbox?: boolean };

    // Active reconciliation fallback if webhook hasn't arrived yet in live mode
    if (status === "pending" && !meta.isSandbox && row.provider_payment_id) {
      try {
        const live = await paymentProvider.fetchPaymentStatus(String(row.provider_payment_id));
        if (live.status === "approved") {
          await grantPaymentIfNotGranted(String(row.id));
          status = "approved";
        } else if (live.status === "rejected" || live.status === "refunded") {
          await sql`UPDATE payments SET status = ${live.status} WHERE id = ${row.id}`;
          status = live.status;
        }
      } catch {
        // Ignore transient polling error
      }
    }

    return NextResponse.json({
      paymentId: row.id,
      status,
      amountCents: Number(row.amount_cents),
      granted: Boolean(row.granted_at) || status === "approved",
    });
  } catch (err) {
    console.error("[payments/status]", err);
    return NextResponse.json({ error: "Erro ao consultar pagamento." }, { status: 500 });
  }
}

/**
 * Sandbox-only endpoint to simulate instant PIX confirmation during local testing.
 */
export async function POST(_req: Request, context: { params: Promise<{ id: string }> }) {
  if (!isSandboxPaymentMode()) {
    return NextResponse.json({ error: "Indisponível em produção." }, { status: 403 });
  }
  const user = await getSessionUser();
  if (!user) {
    return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
  }
  const { id } = await context.params;
  const sql = getSql();
  const rows = await sql`
    SELECT id FROM payments WHERE id = ${id} AND user_id = ${user.id} LIMIT 1
  `;
  if (rows.length === 0) {
    return NextResponse.json({ error: "Pagamento não encontrado." }, { status: 404 });
  }
  const res = await grantPaymentIfNotGranted(id);
  return NextResponse.json({ ok: true, status: "approved", granted: res.granted });
}
