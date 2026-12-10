import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { paymentProvider } from "@/lib/payments/mercadopago";

export async function POST() {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }
    const sql = getSql();
    const rows = await sql`
      SELECT mp_preapproval_id FROM subscriptions WHERE user_id = ${user.id} LIMIT 1
    `;
    const preapprovalId = rows[0]?.mp_preapproval_id as string | null;
    if (preapprovalId) {
      await paymentProvider.cancelRecurring(preapprovalId);
    }
    await sql`
      UPDATE subscriptions
      SET auto_renew_enabled = FALSE,
          mp_preapproval_id = NULL,
          mp_preapproval_amount_cents = NULL,
          updated_at = NOW()
      WHERE user_id = ${user.id}
    `;
    return NextResponse.json({ ok: true });
  } catch (err) {
    console.error("[account/subscription/cancel]", err);
    return NextResponse.json({ error: "Erro ao cancelar renovação automática." }, { status: 500 });
  }
}
