export const MIN_SUPPORT_AMOUNT_CENTS = 100; // R$ 1,00
export const MIN_RECURRING_CARD_AMOUNT_CENTS = 500; // R$ 5,00 (regra de preapproval no cartão)

export interface PixPaymentResult {
  providerPaymentId: string;
  qrCodeBase64: string;
  qrCodeCopyPaste: string;
  expiresAtIso: string;
  isSandbox: boolean;
}

export interface CardOneTimeInput {
  amountCents: number;
  payerEmail: string;
  cardToken: string;
  paymentMethodId: string;
  issuerId?: string;
  installments?: number;
  externalReference: string;
  identificationType?: string;
  identificationNumber?: string;
}

export interface CardOneTimeResult {
  providerPaymentId: string;
  status: "approved" | "pending" | "rejected";
  statusDetail: string;
  isSandbox: boolean;
}

export interface CardRecurringInput {
  amountCents: number;
  payerEmail: string;
  cardToken: string;
  externalReference: string;
}

export interface CardRecurringResult {
  preapprovalId: string;
  status: "authorized" | "pending" | "rejected";
  isSandbox: boolean;
}

export interface PaymentProvider {
  readonly name: string;
  createPix(params: {
    amountCents: number;
    payerEmail: string;
    externalReference: string;
    description: string;
  }): Promise<PixPaymentResult>;

  createCardOneTime(input: CardOneTimeInput): Promise<CardOneTimeResult>;

  createCardRecurring(input: CardRecurringInput): Promise<CardRecurringResult>;

  cancelRecurring(preapprovalId: string): Promise<void>;

  fetchPaymentStatus(providerPaymentId: string): Promise<{
    status: "approved" | "pending" | "rejected" | "refunded";
    externalReference: string;
    amountCents: number;
  }>;
}

export function validateSupportAmount(amountCents: number, recurring: boolean): string | null {
  if (!Number.isFinite(amountCents) || !Number.isInteger(amountCents)) {
    return "Informe um valor válido em reais.";
  }
  if (amountCents < MIN_SUPPORT_AMOUNT_CENTS) {
    return "O apoio mínimo é de R$ 1,00.";
  }
  if (recurring && amountCents < MIN_RECURRING_CARD_AMOUNT_CENTS) {
    return "A renovação automática no cartão está disponível a partir de R$ 5,00. Para valores menores, desmarque a renovação automática.";
  }
  if (amountCents > 500_000) {
    return "Valor máximo por transação excedido.";
  }
  return null;
}

export function parseBrlToCents(raw: string): number | null {
  const cleaned = raw.trim().replace(/^R\$\s*/i, "").replace(/\./g, "").replace(",", ".");
  if (!/^\d+(\.\d{1,2})?$/.test(cleaned)) return null;
  const val = Number(cleaned);
  if (!Number.isFinite(val)) return null;
  return Math.round(val * 100);
}
