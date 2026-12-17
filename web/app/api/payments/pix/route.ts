import crypto from "crypto";
import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { paymentProvider } from "@/lib/payments/mercadopago";
import { validateSupportAmount } from "@/lib/payments/provider";
import { recordOperationalEvent, resolveUserEconomyBand } from "@/lib/auditEvents";

export async function POST(req: Request) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Faça login para apoiar o WiHub." }, { status: 401 });
    }
    const body = (await req.json()) as { amountCents?: number };
    const amountCents = Math.floor(Number(body.amountCents ?? 0));
    const validationErr = validateSupportAmount(amountCents, false);
    if (validationErr) {
      return NextResponse.json({ error: validationErr }, { status: 400 });
    }

    const paymentId = crypto.randomUUID();
    const [pix, econ] = await Promise.all([
      paymentProvider.createPix({
        amountCents,
        payerEmail: user.email,
        externalReference: paymentId,
        description: `Apoio mensal WiHub (+30 dias)`,
      }),
      resolveUserEconomyBand(user.id),
    ]);

    const sql = getSql();
    await sql`
      INSERT INTO payments (id, user_id, provider, provider_payment_id, method, amount_cents, status, days_granted, raw_metadata)
      VALUES (
        ${paymentId},
        ${user.id},
        ${paymentProvider.name},
        ${pix.providerPaymentId},
        'pix',
        ${amountCents},
        'pending',
        30,
        ${JSON.stringify({
          isSandbox: pix.isSandbox,
          expiresAtIso: pix.expiresAtIso,
          economyBand: econ.economyBand,
          titlesWatched30d: econ.titlesWatched30d,
          minutesWatched30d: econ.minutesWatched30d,
        })}::jsonb
      )
    `;

    return NextResponse.json({
      paymentId,
      providerPaymentId: pix.providerPaymentId,
      amountCents,
      qrCodeBase64: pix.qrCodeBase64,
      qrCodeCopyPaste: pix.qrCodeCopyPaste,
      expiresAtIso: pix.expiresAtIso,
      isSandbox: pix.isSandbox,
    });
  } catch (err) {
    console.error("[payments/pix]", err);
    void recordOperationalEvent({
      category: "payment_api",
      severity: "error",
      code: "mp_create_pix_failed",
      message: err instanceof Error ? err.message : "Erro ao gerar PIX",
    });
    return NextResponse.json({ error: "Não foi possível gerar o PIX agora. Tente novamente." }, { status: 500 });
  }
}
