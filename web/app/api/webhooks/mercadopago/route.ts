import crypto from "crypto";
import { NextResponse } from "next/server";
import { getSql } from "@/lib/db";
import { grantPaymentIfNotGranted } from "@/lib/payments/grant";
import { paymentProvider, verifyMercadoPagoWebhookSignature } from "@/lib/payments/mercadopago";
import { recordWebhookEvent } from "@/lib/auditEvents";

export async function POST(req: Request) {
  let eventType = "";
  let dataId = "";
  let body: {
    type?: string;
    action?: string;
    data?: { id?: string | number };
  } = {};

  try {
    const url = new URL(req.url);
    body = (await req.json().catch(() => ({}))) as {
      type?: string;
      action?: string;
      data?: { id?: string | number };
    };

    dataId = String(url.searchParams.get("data.id") ?? body.data?.id ?? "").trim();
    eventType = String(body.type ?? url.searchParams.get("type") ?? "").toLowerCase();

    if (!dataId) {
      await recordWebhookEvent({
        provider: "mercadopago",
        eventType,
        externalId: "",
        signatureValid: true,
        httpStatus: 200,
        outcome: "ignored_missing_data_id",
        payload: { action: body.action ?? null, type: eventType },
      });
      return NextResponse.json({ ok: true, ignored: true });
    }

    const webhookSecret = process.env.MERCADOPAGO_WEBHOOK_SECRET?.trim();
    if (webhookSecret) {
      const valid = verifyMercadoPagoWebhookSignature({
        signatureHeader: req.headers.get("x-signature"),
        requestIdHeader: req.headers.get("x-request-id"),
        dataId,
        secret: webhookSecret,
      });
      if (!valid) {
        await recordWebhookEvent({
          provider: "mercadopago",
          eventType,
          externalId: dataId,
          signatureValid: false,
          httpStatus: 401,
          outcome: "invalid_signature",
          errorMessage: "Assinatura x-signature inválida",
          payload: { action: body.action ?? null, type: eventType },
        });
        return NextResponse.json({ error: "Assinatura inválida." }, { status: 401 });
      }
    }

    if (eventType && eventType !== "payment" && !eventType.includes("payment")) {
      await recordWebhookEvent({
        provider: "mercadopago",
        eventType,
        externalId: dataId,
        signatureValid: true,
        httpStatus: 200,
        outcome: "ignored_event_type",
        payload: { action: body.action ?? null, type: eventType },
      });
      return NextResponse.json({ ok: true, ignored: eventType });
    }

    const live = await paymentProvider.fetchPaymentStatus(dataId);
    const sql = getSql();
    const rows = await sql`
      SELECT id, method, user_id, provider_payment_id FROM payments
      WHERE provider_payment_id = ${dataId}
         OR (id::text = ${live.externalReference} AND ${live.externalReference} <> '')
      LIMIT 1
    `;
    if (rows.length === 0) {
      await recordWebhookEvent({
        provider: "mercadopago",
        eventType: eventType || "payment",
        externalId: dataId,
        signatureValid: true,
        httpStatus: 200,
        outcome: "unmatched",
        payload: { liveStatus: live.status, externalReference: live.externalReference },
      });
      return NextResponse.json({ ok: true, unmatched: true });
    }

    const matched = rows[0];
    let paymentId = matched.id as string;
    let isRenewal = false;

    // Monthly renewal charge for an existing recurring subscription: create an idempotent payment row per charge id
    if (
      matched.method === "card_recurring" &&
      String(matched.provider_payment_id) !== dataId &&
      live.status === "approved"
    ) {
      isRenewal = true;
      const existingCharge = await sql`
        SELECT id FROM payments WHERE provider_payment_id = ${dataId} LIMIT 1
      `;
      if (existingCharge.length > 0) {
        paymentId = existingCharge[0].id as string;
      } else {
        const renewalId = crypto.randomUUID();
        await sql`
          INSERT INTO payments (id, user_id, provider, provider_payment_id, method, amount_cents, status, days_granted, raw_metadata)
          VALUES (
            ${renewalId},
            ${matched.user_id},
            ${paymentProvider.name},
            ${dataId},
            'card_recurring',
            ${Math.max(100, live.amountCents)},
            'pending',
            30,
            ${JSON.stringify({ renewalOf: paymentId })}::jsonb
          )
        `;
        paymentId = renewalId;
      }
    }

    let outcome = `status_${live.status}`;
    if (live.status === "approved") {
      const grantRes = await grantPaymentIfNotGranted(paymentId);
      outcome = grantRes.granted
        ? isRenewal
          ? "granted_renewal"
          : "granted"
        : "already_granted";
    } else if (live.status === "rejected" || live.status === "refunded") {
      await sql`UPDATE payments SET status = ${live.status} WHERE id = ${paymentId}`;
      outcome = `marked_${live.status}`;
    }

    await recordWebhookEvent({
      provider: "mercadopago",
      eventType: eventType || "payment",
      externalId: dataId,
      signatureValid: true,
      httpStatus: 200,
      outcome,
      payload: { paymentId, liveStatus: live.status, isRenewal, amountCents: live.amountCents },
    });

    return NextResponse.json({ ok: true });
  } catch (err) {
    console.error("[webhooks/mercadopago]", err);
    await recordWebhookEvent({
      provider: "mercadopago",
      eventType: eventType || "payment",
      externalId: dataId,
      signatureValid: true,
      httpStatus: 500,
      outcome: "error",
      errorMessage: err instanceof Error ? err.message : "Erro interno no webhook",
      payload: { action: body.action ?? null },
    });
    return NextResponse.json({ error: "Erro no processamento do webhook." }, { status: 500 });
  }
}
