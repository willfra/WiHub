import crypto from "crypto";
import { NextResponse } from "next/server";
import { getSessionUser } from "@/lib/auth";
import { getSql } from "@/lib/db";
import { grantPaymentIfNotGranted } from "@/lib/payments/grant";
import { paymentProvider } from "@/lib/payments/mercadopago";
import { validateSupportAmount } from "@/lib/payments/provider";
import { recordOperationalEvent, resolveUserEconomyBand } from "@/lib/auditEvents";

export async function POST(req: Request) {
  try {
    const user = await getSessionUser();
    if (!user) {
      return NextResponse.json({ error: "Faça login para apoiar o WiHub." }, { status: 401 });
    }

    const body = (await req.json()) as {
      amountCents?: number;
      recurring?: boolean;
      cardToken?: string;
      paymentMethodId?: string;
      issuerId?: string;
      installments?: number;
      identificationType?: string;
      identificationNumber?: string;
    };

    const amountCents = Math.floor(Number(body.amountCents ?? 0));
    const recurring = Boolean(body.recurring);
    const validationErr = validateSupportAmount(amountCents, recurring);
    if (validationErr) {
      return NextResponse.json({ error: validationErr }, { status: 400 });
    }

    const paymentId = crypto.randomUUID();
    const sql = getSql();
    const econ = await resolveUserEconomyBand(user.id);

    if (recurring) {
      const subRes = await paymentProvider.createCardRecurring({
        amountCents,
        payerEmail: user.email,
        cardToken: body.cardToken ?? "sandbox_token",
        externalReference: paymentId,
      });

      const status = subRes.status === "authorized" ? "pending" : subRes.status;
      await sql`
        INSERT INTO payments (id, user_id, provider, provider_payment_id, method, amount_cents, status, days_granted, raw_metadata)
        VALUES (
          ${paymentId},
          ${user.id},
          ${paymentProvider.name},
          ${subRes.preapprovalId},
          'card_recurring',
          ${amountCents},
          ${status},
          30,
          ${JSON.stringify({
            isSandbox: subRes.isSandbox,
            preapprovalId: subRes.preapprovalId,
            economyBand: econ.economyBand,
            titlesWatched30d: econ.titlesWatched30d,
            minutesWatched30d: econ.minutesWatched30d,
          })}::jsonb
        )
      `;

      if (subRes.status === "authorized") {
        await grantPaymentIfNotGranted(paymentId);
        await sql`
          UPDATE subscriptions
          SET mp_preapproval_id = ${subRes.preapprovalId},
              mp_preapproval_amount_cents = ${amountCents},
              auto_renew_enabled = TRUE,
              updated_at = NOW()
          WHERE user_id = ${user.id}
        `;
        return NextResponse.json({
          ok: true,
          paymentId,
          status: "approved",
          recurring: true,
          isSandbox: subRes.isSandbox,
        });
      }

      return NextResponse.json({
        ok: subRes.status === "pending",
        paymentId,
        status: subRes.status,
        recurring: true,
      });
    }

    const cardRes = await paymentProvider.createCardOneTime({
      amountCents,
      payerEmail: user.email,
      cardToken: body.cardToken ?? "sandbox_token",
      paymentMethodId: body.paymentMethodId ?? "visa",
      issuerId: body.issuerId,
      installments: body.installments ?? 1,
      externalReference: paymentId,
      identificationType: body.identificationType,
      identificationNumber: body.identificationNumber,
    });

    await sql`
      INSERT INTO payments (id, user_id, provider, provider_payment_id, method, amount_cents, status, days_granted, raw_metadata)
      VALUES (
        ${paymentId},
        ${user.id},
        ${paymentProvider.name},
        ${cardRes.providerPaymentId},
        'card_once',
        ${amountCents},
        ${cardRes.status === "approved" ? "pending" : cardRes.status},
        30,
        ${JSON.stringify({
          isSandbox: cardRes.isSandbox,
          statusDetail: cardRes.statusDetail,
          economyBand: econ.economyBand,
          titlesWatched30d: econ.titlesWatched30d,
          minutesWatched30d: econ.minutesWatched30d,
        })}::jsonb
      )
    `;

    if (cardRes.status === "approved") {
      await grantPaymentIfNotGranted(paymentId);
    }

    return NextResponse.json({
      ok: cardRes.status !== "rejected",
      paymentId,
      status: cardRes.status,
      statusDetail: cardRes.statusDetail,
      recurring: false,
      isSandbox: cardRes.isSandbox,
    });
  } catch (err) {
    console.error("[payments/card]", err);
    void recordOperationalEvent({
      category: "payment_api",
      severity: "error",
      code: "mp_create_card_failed",
      message: err instanceof Error ? err.message : "Erro ao processar pagamento com cartão",
    });
    return NextResponse.json({ error: "Não foi possível processar o cartão. Verifique os dados e tente novamente." }, { status: 500 });
  }
}
