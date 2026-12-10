"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import Script from "next/script";
import type { EconomyReport } from "@/lib/economy";
import { MIN_RECURRING_CARD_AMOUNT_CENTS, MIN_SUPPORT_AMOUNT_CENTS, parseBrlToCents } from "@/lib/payments/provider";

interface SupportClientProps {
  userEmail: string;
  statusLabel: string;
  daysRemaining: number;
  graceDaysRemaining: number;
  economy: EconomyReport;
  sandboxMode: boolean;
  mpPublicKey: string;
}

interface PixState {
  paymentId: string;
  amountCents: number;
  qrCodeBase64: string;
  qrCodeCopyPaste: string;
  expiresAtIso: string;
  isSandbox: boolean;
}

export function SupportClient({
  userEmail,
  statusLabel,
  daysRemaining,
  graceDaysRemaining,
  economy,
  sandboxMode,
  mpPublicKey,
}: SupportClientProps) {
  const [amountInput, setAmountInput] = useState("");
  const [tab, setTab] = useState<"pix" | "card">("pix");
  const [recurring, setRecurring] = useState(false);
  const [cardNumber, setCardNumber] = useState("");
  const [cardHolder, setCardHolder] = useState("");
  const [cardExpiry, setCardExpiry] = useState("");
  const [cardCvv, setCardCvv] = useState("");
  const [cardCpf, setCardCpf] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [copied, setCopied] = useState(false);
  const [pixState, setPixState] = useState<PixState | null>(null);
  const [approvedAmountCents, setApprovedAmountCents] = useState<number | null>(null);

  const parsedCents = parseBrlToCents(amountInput);
  const isAmountValid = parsedCents !== null && parsedCents >= MIN_SUPPORT_AMOUNT_CENTS;
  const canRecur = parsedCents !== null && parsedCents >= MIN_RECURRING_CARD_AMOUNT_CENTS;

  useEffect(() => {
    if (!canRecur && recurring) {
      setRecurring(false);
    }
  }, [canRecur, recurring]);

  // Poll PIX confirmation every 3.5s
  useEffect(() => {
    if (!pixState || approvedAmountCents !== null) return;
    const timer = setInterval(async () => {
      try {
        const res = await fetch(`/api/payments/${pixState.paymentId}/status`);
        if (!res.ok) return;
        const data = (await res.json()) as { status?: string; granted?: boolean; amountCents?: number };
        if (data.status === "approved" || data.granted) {
          setApprovedAmountCents(data.amountCents ?? pixState.amountCents);
        }
      } catch {
        // retry next tick
      }
    }, 3500);
    return () => clearInterval(timer);
  }, [pixState, approvedAmountCents]);

  async function handleCreatePix(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    if (!parsedCents || parsedCents < MIN_SUPPORT_AMOUNT_CENTS) {
      setError("Digite um valor a partir de R$ 1,00.");
      return;
    }
    setLoading(true);
    try {
      const res = await fetch("/api/payments/pix", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ amountCents: parsedCents }),
      });
      const data = (await res.json()) as PixState & { error?: string };
      if (!res.ok) {
        setError(data.error || "Não foi possível gerar o PIX.");
        return;
      }
      setPixState(data);
    } catch {
      setError("Erro de conexão ao gerar o PIX.");
    } finally {
      setLoading(false);
    }
  }

  async function handleSimulateSandboxPix() {
    if (!pixState) return;
    setLoading(true);
    try {
      const res = await fetch(`/api/payments/${pixState.paymentId}/status`, { method: "POST" });
      if (res.ok) {
        setApprovedAmountCents(pixState.amountCents);
      }
    } finally {
      setLoading(false);
    }
  }

  async function handleCardSubmit(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    if (!parsedCents || parsedCents < MIN_SUPPORT_AMOUNT_CENTS) {
      setError("Digite um valor a partir de R$ 1,00.");
      return;
    }
    if (recurring && parsedCents < MIN_RECURRING_CARD_AMOUNT_CENTS) {
      setError("A renovação automática no cartão exige valor mínimo de R$ 5,00.");
      return;
    }

    setLoading(true);
    try {
      let cardToken = "sandbox_card_token";
      const cleanDigits = cardNumber.replace(/\D/g, "");
      let paymentMethodId = cleanDigits.startsWith("5") ? "master" : "visa";
      let issuerId: string | undefined;

      if (mpPublicKey && !sandboxMode) {
        // Production tokenization via MercadoPago.js v2 (loads when NEXT_PUBLIC_MERCADOPAGO_PUBLIC_KEY is set)
        type MpInstance = {
          getPaymentMethods: (opts: { bin: string }) => Promise<{
            results?: Array<{ id?: string; issuer?: { id?: string | number } }>;
          }>;
          createCardToken: (p: Record<string, string>) => Promise<{ id: string }>;
        };
        const mpGlobal = (window as unknown as { MercadoPago?: new (pk: string, opts?: { locale?: string }) => MpInstance }).MercadoPago;
        if (!mpGlobal) {
          setError("SDK de pagamento ainda carregando. Tente novamente em 2 segundos.");
          return;
        }
        const [expMonth, expYearRaw] = cardExpiry.split("/").map((s) => s.trim());
        const expYear = expYearRaw && expYearRaw.length === 2 ? `20${expYearRaw}` : expYearRaw;
        const mp = new mpGlobal(mpPublicKey, { locale: "pt-BR" });
        if (cleanDigits.length >= 6) {
          try {
            const pm = await mp.getPaymentMethods({ bin: cleanDigits.slice(0, 6) });
            const first = pm.results?.[0];
            if (first?.id) paymentMethodId = first.id;
            if (first?.issuer?.id) issuerId = String(first.issuer.id);
          } catch {
            // fallback to prefix detection
          }
        }
        const tok = await mp.createCardToken({
          cardNumber: cleanDigits,
          cardholderName: cardHolder.trim(),
          cardExpirationMonth: expMonth || "",
          cardExpirationYear: expYear || "",
          securityCode: cardCvv.replace(/\D/g, ""),
          identificationType: "CPF",
          identificationNumber: cardCpf.replace(/\D/g, ""),
        });
        cardToken = tok.id;
      }

      const res = await fetch("/api/payments/card", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          amountCents: parsedCents,
          recurring,
          cardToken,
          paymentMethodId,
          issuerId,
          identificationType: "CPF",
          identificationNumber: cardCpf.replace(/\D/g, ""),
        }),
      });
      const data = (await res.json()) as { ok?: boolean; status?: string; error?: string };
      if (!res.ok || data.status === "rejected") {
        setError(data.error || "Pagamento não aprovado pela operadora. Tente outro cartão ou PIX.");
        return;
      }
      setApprovedAmountCents(parsedCents);
    } catch {
      setError("Não foi possível concluir o pagamento no cartão.");
    } finally {
      setLoading(false);
    }
  }

  if (approvedAmountCents !== null) {
    const brl = (approvedAmountCents / 100).toLocaleString("pt-BR", {
      style: "currency",
      currency: "BRL",
    });
    return (
      <div className="wihub-card mx-auto max-w-lg p-8 text-center space-y-5">
        <div className="mx-auto flex h-16 w-16 items-center justify-center rounded-full bg-[#ddf477] text-[#081413] text-3xl font-black">
          ✓
        </div>
        <h1 className="text-2xl font-black">Muito obrigado pelo apoio!</h1>
        <p className="text-sm text-[#f7f5ea]/80">
          Seu apoio de <strong className="text-[#ddf477]">{brl}</strong> foi confirmado e{" "}
          <strong>+30 dias</strong> já foram adicionados à sua conta (<strong>{userEmail}</strong>).
          Sua TV será liberada automaticamente em instantes.
        </p>
        <div className="pt-2">
          <Link href="/conta" className="wihub-btn-primary inline-block px-6 py-3 text-sm">
            Ver minha conta
          </Link>
        </div>
      </div>
    );
  }

  return (
    <div className="grid gap-6 lg:grid-cols-12">
      {mpPublicKey && !sandboxMode && (
        <Script src="https://sdk.mercadopago.com/js/v2" strategy="afterInteractive" />
      )}
      {/* Coluna de Valor Real & Economia */}
      <div className="lg:col-span-5 space-y-4">
        <div className="wihub-card p-6 space-y-4">
          <div className="flex items-center justify-between gap-2">
            <span className="rounded-full bg-[#ddf477]/15 border border-[#ddf477]/35 px-3 py-1 text-xs font-bold text-[#ddf477]">
              {statusLabel}
            </span>
            <span className="text-xs text-[#f7f5ea]/60">
              {daysRemaining > 0
                ? `${daysRemaining} dia(s) restante(s)`
                : graceDaysRemaining > 0
                ? `${graceDaysRemaining} dia(s) de carência`
                : "Zona de streaming pausada"}
            </span>
          </div>

          <h1 className="text-2xl font-black leading-tight">
            Quanto o WiHub economizou para você este mês?
          </h1>

          <p className="text-sm text-[#f7f5ea]/85">{economy.headline}</p>

          <div className="rounded-2xl border border-[#ddf477]/25 bg-[#081413]/75 p-4 space-y-1.5">
            <p className="text-[11px] font-bold uppercase tracking-wider text-[#ddf477]">
              Economia estimada frente a assinaturas separadas
            </p>
            <p className="text-2xl font-black text-[#f7f5ea]">
              R$ {economy.estimatedMarketMinBrl} – R$ {economy.estimatedMarketMaxBrl}
              <span className="text-sm font-medium text-[#f7f5ea]/60"> / mês</span>
            </p>
            <p className="text-xs text-[#f7f5ea]/65">{economy.comparisonLine}</p>
          </div>

          <p className="text-xs text-[#f7f5ea]/75 leading-relaxed">{economy.supportCallout}</p>
        </div>
      </div>

      {/* Coluna de Pagamento (Valor Livre >= R$ 1,00) */}
      <div className="lg:col-span-7">
        <div className="wihub-card p-6 sm:p-8 space-y-6">
          <div className="space-y-2">
            <label className="block text-sm font-bold text-[#f7f5ea]">
              Escolha o valor do seu apoio mensal (a partir de R$ 1,00)
              <div className="relative mt-2">
                <span className="pointer-events-none absolute left-4 top-1/2 -translate-y-1/2 text-lg font-bold text-[#ddf477]">
                  R$
                </span>
                <input
                  type="text"
                  inputMode="decimal"
                  placeholder="Digite o valor desejado (ex.: 1,00)"
                  value={amountInput}
                  onChange={(e) => {
                    setAmountInput(e.target.value.replace(/[^0-9.,]/g, ""));
                    setPixState(null);
                    setError("");
                  }}
                  className="wihub-input pl-12 text-xl font-extrabold"
                />
              </div>
            </label>
            <p className="text-xs text-[#f7f5ea]/60">
              Cada apoio libera <strong>+30 dias completos</strong> para até 3 TVs na sua conta (se renovar antes de vencer, os dias acumulam).
            </p>
          </div>

          {/* Abas PIX / Cartão */}
          <div className="grid grid-cols-2 gap-2 rounded-xl bg-[#081413]/75 p-1">
            <button
              type="button"
              onClick={() => {
                setTab("pix");
                setError("");
              }}
              className={`rounded-lg py-2.5 text-sm font-bold transition ${
                tab === "pix" ? "bg-[#ddf477] text-[#081413]" : "text-[#f7f5ea]/75 hover:text-[#f7f5ea]"
              }`}
            >
              PIX (instantâneo)
            </button>
            <button
              type="button"
              onClick={() => {
                setTab("card");
                setPixState(null);
                setError("");
              }}
              className={`rounded-lg py-2.5 text-sm font-bold transition ${
                tab === "card" ? "bg-[#ddf477] text-[#081413]" : "text-[#f7f5ea]/75 hover:text-[#f7f5ea]"
              }`}
            >
              Cartão de crédito
            </button>
          </div>

          {tab === "pix" && !pixState && (
            <form onSubmit={handleCreatePix} className="space-y-4">
              <button
                type="submit"
                disabled={loading || !isAmountValid}
                className="wihub-btn-primary w-full py-3.5 text-sm"
              >
                {loading ? "Gerando PIX..." : "Gerar QR Code e PIX Copia e Cola"}
              </button>
            </form>
          )}

          {tab === "pix" && pixState && (
            <div className="space-y-4 rounded-2xl border border-[#ddf477]/30 bg-[#081413]/80 p-5 text-center">
              <p className="text-sm font-bold text-[#ddf477]">
                PIX gerado:{" "}
                {(pixState.amountCents / 100).toLocaleString("pt-BR", {
                  style: "currency",
                  currency: "BRL",
                })}
              </p>

              {pixState.qrCodeBase64 ? (
                <img
                  src={`data:image/png;base64,${pixState.qrCodeBase64}`}
                  alt="QR Code PIX"
                  className="mx-auto h-52 w-52 rounded-xl bg-white p-2"
                />
              ) : (
                <div className="mx-auto flex h-44 w-44 items-center justify-center rounded-xl border border-dashed border-[#ddf477]/40 bg-[#102927] p-4 text-xs text-[#f7f5ea]/75">
                  Modo Sandbox PIX ativo (configure o token Mercado Pago para exibir o QR bancário real)
                </div>
              )}

              <div className="space-y-2 text-left">
                <p className="text-xs font-semibold text-[#f7f5ea]/70">Código PIX Copia e Cola:</p>
                <div className="flex gap-2">
                  <input
                    type="text"
                    readOnly
                    value={pixState.qrCodeCopyPaste}
                    className="wihub-input text-xs font-mono"
                  />
                  <button
                    type="button"
                    onClick={() => {
                      navigator.clipboard?.writeText(pixState.qrCodeCopyPaste);
                      setCopied(true);
                      setTimeout(() => setCopied(false), 2000);
                    }}
                    className="wihub-btn-primary shrink-0 px-4 text-xs"
                  >
                    {copied ? "Copiado!" : "Copiar"}
                  </button>
                </div>
              </div>

              <p className="text-xs text-[#f7f5ea]/60">
                Aguardando confirmação automática do banco... Assim que pagar, sua TV libera sozinha.
              </p>

              {pixState.isSandbox && (
                <button
                  type="button"
                  disabled={loading}
                  onClick={handleSimulateSandboxPix}
                  className="wihub-btn-ghost w-full py-2.5 text-xs font-semibold text-[#ddf477]"
                >
                  [Sandbox] Simular confirmação do PIX agora
                </button>
              )}
            </div>
          )}

          {tab === "card" && (
            <form onSubmit={handleCardSubmit} className="space-y-4">
              {sandboxMode && (
                <div className="rounded-xl border border-[#ddf477]/35 bg-[#ddf477]/10 px-3.5 py-2.5 text-xs text-[#ddf477]">
                  Modo Sandbox ativo: o pagamento no cartão será simulado localmente até você inserir as credenciais do Mercado Pago.
                </div>
              )}

              <label className="block text-xs font-semibold text-[#f7f5ea]/80">
                Número do cartão
                <input
                  type="text"
                  inputMode="numeric"
                  required={!sandboxMode}
                  placeholder="0000 0000 0000 0000"
                  value={cardNumber}
                  onChange={(e) => setCardNumber(e.target.value)}
                  className="wihub-input mt-1 text-sm"
                />
              </label>

              <label className="block text-xs font-semibold text-[#f7f5ea]/80">
                Nome impresso no cartão
                <input
                  type="text"
                  required={!sandboxMode}
                  placeholder="COMO NO CARTÃO"
                  value={cardHolder}
                  onChange={(e) => setCardHolder(e.target.value)}
                  className="wihub-input mt-1 text-sm"
                />
              </label>

              <div className="grid grid-cols-3 gap-3">
                <label className="block text-xs font-semibold text-[#f7f5ea]/80">
                  Validade
                  <input
                    type="text"
                    required={!sandboxMode}
                    placeholder="MM/AA"
                    value={cardExpiry}
                    onChange={(e) => setCardExpiry(e.target.value)}
                    className="wihub-input mt-1 text-sm"
                  />
                </label>
                <label className="block text-xs font-semibold text-[#f7f5ea]/80">
                  CVV
                  <input
                    type="text"
                    inputMode="numeric"
                    required={!sandboxMode}
                    placeholder="123"
                    value={cardCvv}
                    onChange={(e) => setCardCvv(e.target.value)}
                    className="wihub-input mt-1 text-sm"
                  />
                </label>
                <label className="block text-xs font-semibold text-[#f7f5ea]/80">
                  CPF do titular
                  <input
                    type="text"
                    inputMode="numeric"
                    required={!sandboxMode}
                    placeholder="000.000.000-00"
                    value={cardCpf}
                    onChange={(e) => setCardCpf(e.target.value)}
                    className="wihub-input mt-1 text-sm"
                  />
                </label>
              </div>

              <label className="flex items-start gap-3 rounded-xl border border-[#f7f5ea]/15 bg-[#081413]/55 p-3.5 text-xs">
                <input
                  type="checkbox"
                  checked={recurring}
                  disabled={!canRecur}
                  onChange={(e) => setRecurring(e.target.checked)}
                  className="mt-0.5 h-4 w-4 accent-[#ddf477]"
                />
                <span className={canRecur ? "text-[#f7f5ea]/90" : "text-[#f7f5ea]/45"}>
                  <strong>Renovar automaticamente todo mês</strong> com este mesmo valor (cancele em 1 clique quando quiser em Minha conta).
                  {!canRecur && " Disponível para apoios a partir de R$ 5,00 no cartão."}
                </span>
              </label>

              <button
                type="submit"
                disabled={loading || !isAmountValid}
                className="wihub-btn-primary w-full py-3.5 text-sm"
              >
                {loading
                  ? "Processando apoio..."
                  : recurring
                  ? "Confirmar apoio mensal recorrente"
                  : "Confirmar apoio de 30 dias"}
              </button>
            </form>
          )}

          {error && (
            <p className="rounded-xl border border-red-400/35 bg-red-500/15 px-3.5 py-2.5 text-xs text-red-200">
              {error}
            </p>
          )}
        </div>
      </div>
    </div>
  );
}
