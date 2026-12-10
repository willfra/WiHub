import crypto from "crypto";
import QRCode from "qrcode";
import { getAppBaseUrl } from "../db";
import {
  CardOneTimeInput,
  CardOneTimeResult,
  CardRecurringInput,
  CardRecurringResult,
  PaymentProvider,
  PixPaymentResult,
} from "./provider";

const MP_API_BASE = "https://api.mercadopago.com";

function getAccessToken(): string | null {
  const t = process.env.MERCADOPAGO_ACCESS_TOKEN?.trim();
  return t && t.length > 10 ? t : null;
}

export function isSandboxPaymentMode(): boolean {
  return !getAccessToken() && process.env.WIHUB_ALLOW_SANDBOX_PAYMENTS === "true";
}

/**
 * Verifies Mercado Pago webhook HMAC-SHA256 `x-signature` header:
 * Header format: `ts=<timestamp>,v1=<hex_hmac>`
 * Manifest: `id:<dataId>;request-id:<x-request-id>;ts:<ts>;`
 */
export function verifyMercadoPagoWebhookSignature(params: {
  signatureHeader: string | null;
  requestIdHeader: string | null;
  dataId: string;
  secret: string;
}): boolean {
  const { signatureHeader, requestIdHeader, dataId, secret } = params;
  if (!signatureHeader || !secret) return false;

  const parts: Record<string, string> = {};
  for (const segment of signatureHeader.split(",")) {
    const [k, v] = segment.split("=", 2);
    if (k && v) parts[k.trim()] = v.trim();
  }
  const ts = parts["ts"];
  const v1 = parts["v1"];
  if (!ts || !v1) return false;

  const manifest = `id:${dataId};request-id:${requestIdHeader ?? ""};ts:${ts};`;
  const computed = crypto.createHmac("sha256", secret).update(manifest, "utf8").digest("hex");
  if (computed.length !== v1.length) return false;
  return crypto.timingSafeEqual(Buffer.from(computed, "utf8"), Buffer.from(v1, "utf8"));
}

export class MercadoPagoProvider implements PaymentProvider {
  readonly name = "mercadopago";

  async createPix(params: {
    amountCents: number;
    payerEmail: string;
    externalReference: string;
    description: string;
  }): Promise<PixPaymentResult> {
    const token = getAccessToken();
    const expiresAt = new Date(Date.now() + 30 * 60 * 1000);

    if (!token) {
      if (!isSandboxPaymentMode()) {
        throw new Error("MERCADOPAGO_ACCESS_TOKEN não configurado.");
      }
      const fakeId = `sandbox_pix_${crypto.randomBytes(6).toString("hex")}`;
      const brl = (params.amountCents / 100).toFixed(2);
      const copyPaste = `00020126580014BR.GOV.BCB.PIX0136wihub-sandbox-${fakeId}520400005303986540${brl.length}${brl}5802BR5910WIHUB DEMO6009SAO PAULO62070503***6304ABCD`;
      const qrPngBuf = await QRCode.toBuffer(copyPaste, { width: 260, margin: 1 });
      return {
        providerPaymentId: fakeId,
        qrCodeBase64: qrPngBuf.toString("base64"),
        qrCodeCopyPaste: copyPaste,
        expiresAtIso: expiresAt.toISOString(),
        isSandbox: true,
      };
    }

    const webhookUrl = `${getAppBaseUrl()}/api/webhooks/mercadopago`;
    const body = {
      transaction_amount: Number((params.amountCents / 100).toFixed(2)),
      description: params.description,
      payment_method_id: "pix",
      external_reference: params.externalReference,
      date_of_expiration: expiresAt.toISOString(),
      notification_url: webhookUrl,
      payer: {
        email: params.payerEmail,
      },
    };

    const res = await fetch(`${MP_API_BASE}/v1/payments`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "application/json",
        "X-Idempotency-Key": params.externalReference,
      },
      body: JSON.stringify(body),
    });
    const data = (await res.json()) as Record<string, unknown>;
    if (!res.ok) {
      throw new Error(`Mercado Pago PIX erro (${res.status}): ${JSON.stringify(data)}`);
    }

    const poi = (data.point_of_interaction as Record<string, unknown> | undefined)
      ?.transaction_data as Record<string, unknown> | undefined;

    return {
      providerPaymentId: String(data.id),
      qrCodeBase64: String(poi?.qr_code_base64 ?? ""),
      qrCodeCopyPaste: String(poi?.qr_code ?? ""),
      expiresAtIso: expiresAt.toISOString(),
      isSandbox: false,
    };
  }

  async createCardOneTime(input: CardOneTimeInput): Promise<CardOneTimeResult> {
    const token = getAccessToken();
    if (!token) {
      if (!isSandboxPaymentMode()) {
        throw new Error("MERCADOPAGO_ACCESS_TOKEN não configurado.");
      }
      return {
        providerPaymentId: `sandbox_card_${crypto.randomBytes(6).toString("hex")}`,
        status: "approved",
        statusDetail: "accredited_sandbox",
        isSandbox: true,
      };
    }

    const webhookUrl = `${getAppBaseUrl()}/api/webhooks/mercadopago`;
    const body: Record<string, unknown> = {
      transaction_amount: Number((input.amountCents / 100).toFixed(2)),
      token: input.cardToken,
      description: "Apoio mensal WiHub (+30 dias)",
      installments: input.installments ?? 1,
      payment_method_id: input.paymentMethodId,
      external_reference: input.externalReference,
      notification_url: webhookUrl,
      payer: {
        email: input.payerEmail,
        ...(input.identificationType && input.identificationNumber
          ? {
              identification: {
                type: input.identificationType,
                number: input.identificationNumber,
              },
            }
          : {}),
      },
    };
    if (input.issuerId) body.issuer_id = Number(input.issuerId);

    const res = await fetch(`${MP_API_BASE}/v1/payments`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "application/json",
        "X-Idempotency-Key": input.externalReference,
      },
      body: JSON.stringify(body),
    });
    const data = (await res.json()) as Record<string, unknown>;
    if (!res.ok) {
      throw new Error(`Mercado Pago Cartão erro (${res.status}): ${JSON.stringify(data)}`);
    }

    const rawStatus = String(data.status ?? "pending");
    const status =
      rawStatus === "approved"
        ? "approved"
        : rawStatus === "rejected" || rawStatus === "cancelled"
        ? "rejected"
        : "pending";

    return {
      providerPaymentId: String(data.id),
      status,
      statusDetail: String(data.status_detail ?? ""),
      isSandbox: false,
    };
  }

  async createCardRecurring(input: CardRecurringInput): Promise<CardRecurringResult> {
    const token = getAccessToken();
    if (!token) {
      if (!isSandboxPaymentMode()) {
        throw new Error("MERCADOPAGO_ACCESS_TOKEN não configurado.");
      }
      return {
        preapprovalId: `sandbox_sub_${crypto.randomBytes(6).toString("hex")}`,
        status: "authorized",
        isSandbox: true,
      };
    }

    const body = {
      reason: "Apoio mensal recorrente WiHub",
      external_reference: input.externalReference,
      payer_email: input.payerEmail,
      card_token_id: input.cardToken,
      auto_recurring: {
        frequency: 1,
        frequency_type: "months",
        transaction_amount: Number((input.amountCents / 100).toFixed(2)),
        currency_id: "BRL",
      },
      back_url: `${getAppBaseUrl()}/conta`,
      status: "authorized",
    };

    const res = await fetch(`${MP_API_BASE}/preapproval`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "application/json",
        "X-Idempotency-Key": input.externalReference,
      },
      body: JSON.stringify(body),
    });
    const data = (await res.json()) as Record<string, unknown>;
    if (!res.ok) {
      throw new Error(`Mercado Pago Assinatura erro (${res.status}): ${JSON.stringify(data)}`);
    }

    const rawStatus = String(data.status ?? "pending");
    const status =
      rawStatus === "authorized" ? "authorized" : rawStatus === "cancelled" ? "rejected" : "pending";

    return {
      preapprovalId: String(data.id),
      status,
      isSandbox: false,
    };
  }

  async cancelRecurring(preapprovalId: string): Promise<void> {
    const token = getAccessToken();
    if (!token || preapprovalId.startsWith("sandbox_")) return;
    await fetch(`${MP_API_BASE}/preapproval/${encodeURIComponent(preapprovalId)}`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ status: "cancelled" }),
    });
  }

  async fetchPaymentStatus(providerPaymentId: string): Promise<{
    status: "approved" | "pending" | "rejected" | "refunded";
    externalReference: string;
    amountCents: number;
  }> {
    const token = getAccessToken();
    if (!token) {
      return { status: "approved", externalReference: "", amountCents: 100 };
    }
    const res = await fetch(`${MP_API_BASE}/v1/payments/${encodeURIComponent(providerPaymentId)}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    const data = (await res.json()) as Record<string, unknown>;
    if (!res.ok) {
      throw new Error(`Falha ao consultar pagamento ${providerPaymentId} (${res.status})`);
    }
    const raw = String(data.status ?? "pending");
    const status =
      raw === "approved"
        ? "approved"
        : raw === "refunded" || raw === "charged_back"
        ? "refunded"
        : raw === "rejected" || raw === "cancelled"
        ? "rejected"
        : "pending";
    return {
      status,
      externalReference: String(data.external_reference ?? ""),
      amountCents: Math.round(Number(data.transaction_amount ?? 0) * 100),
    };
  }
}

export const paymentProvider = new MercadoPagoProvider();
