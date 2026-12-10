"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import Script from "next/script";
import type { EconomyReport } from "@/lib/economy";
import {
  MIN_RECURRING_CARD_AMOUNT_CENTS,
  MIN_SUPPORT_AMOUNT_CENTS,
  parseBrlToCents,
} from "@/lib/payments/provider";
import { EditorialSplitLayout } from "./EditorialSplitLayout";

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

function formatCardNumber(raw: string): string {
  const digits = raw.replace(/\D/g, "").slice(0, 16);
  return digits.replace(/(\d{4})(?=\d)/g, "$1 ");
}

function formatExpiry(raw: string): string {
  const digits = raw.replace(/\D/g, "").slice(0, 4);
  if (digits.length >= 3) return `${digits.slice(0, 2)}/${digits.slice(2)}`;
  return digits;
}

function formatCpf(raw: string): string {
  const d = raw.replace(/\D/g, "").slice(0, 11);
  if (d.length > 9) return `${d.slice(0, 3)}.${d.slice(3, 6)}.${d.slice(6, 9)}-${d.slice(9)}`;
  if (d.length > 6) return `${d.slice(0, 3)}.${d.slice(3, 6)}.${d.slice(6)}`;
  if (d.length > 3) return `${d.slice(0, 3)}.${d.slice(3)}`;
  return d;
}

function detectCardBrandLabel(digits: string): string {
  if (!digits) return "";
  if (/^4/.test(digits)) return "VISA";
  if (/^(5[1-5]|2[2-7])/.test(digits)) return "MASTERCARD";
  if (/^(4011|4312|4389|4514|4576|5041|5067|5090|6277|6362|6363|650|6516|6550)/.test(digits)) return "ELO";
  if (/^3[47]/.test(digits)) return "AMEX";
  if (/^(606282|3841)/.test(digits)) return "HIPERCARD";
  return "";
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
  const [amountTouched, setAmountTouched] = useState(false);
  const [tab, setTab] = useState<"pix" | "card">("pix");
  const [swappingTab, setSwappingTab] = useState(false);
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
  const cardDigits = cardNumber.replace(/\D/g, "");
  const brandLabel = detectCardBrandLabel(cardDigits);

  useEffect(() => {
    if (!canRecur && recurring) {
      setRecurring(false);
    }
  }, [canRecur, recurring]);

  useEffect(() => {
    if (!pixState || approvedAmountCents !== null) return;
    const timer = window.setInterval(async () => {
      try {
        const res = await fetch(`/api/payments/${pixState.paymentId}/status`);
        if (!res.ok) return;
        const data = (await res.json()) as {
          status?: string;
          granted?: boolean;
          amountCents?: number;
        };
        if (data.status === "approved" || data.granted) {
          setApprovedAmountCents(data.amountCents ?? pixState.amountCents);
        }
      } catch {
        // retry next tick
      }
    }, 3500);
    return () => window.clearInterval(timer);
  }, [pixState, approvedAmountCents]);

  function switchMethod(next: "pix" | "card") {
    if (next === tab) return;
    setError("");
    setSwappingTab(true);
    window.setTimeout(() => {
      setTab(next);
      if (next === "card") setPixState(null);
      setSwappingTab(false);
    }, 100);
  }

  async function handleCreatePix(e: React.FormEvent) {
    e.preventDefault();
    setAmountTouched(true);
    setError("");
    if (!parsedCents || parsedCents < MIN_SUPPORT_AMOUNT_CENTS) {
      setError("Informe qualquer valor a partir de R$ 1,00.");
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
        setError(data.error || "Não foi possível gerar o código PIX.");
        return;
      }
      setPixState(data);
    } catch {
      setError("Sem conexão ao gerar o PIX. Tente novamente.");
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
    setAmountTouched(true);
    setError("");
    if (!parsedCents || parsedCents < MIN_SUPPORT_AMOUNT_CENTS) {
      setError("Informe qualquer valor a partir de R$ 1,00.");
      return;
    }
    if (recurring && parsedCents < MIN_RECURRING_CARD_AMOUNT_CENTS) {
      setError("A renovação automática exige valor a partir de R$ 5,00.");
      return;
    }

    setLoading(true);
    try {
      let cardToken = "sandbox_card_token";
      let paymentMethodId = cardDigits.startsWith("5") ? "master" : "visa";
      let issuerId: string | undefined;

      if (mpPublicKey && !sandboxMode) {
        type MpInstance = {
          getPaymentMethods: (opts: { bin: string }) => Promise<{
            results?: Array<{ id?: string; issuer?: { id?: string | number } }>;
          }>;
          createCardToken: (p: Record<string, string>) => Promise<{ id: string }>;
        };
        const mpGlobal = (
          window as unknown as {
            MercadoPago?: new (pk: string, opts?: { locale?: string }) => MpInstance;
          }
        ).MercadoPago;
        if (!mpGlobal) {
          setError("Módulo de segurança do cartão carregando. Tente novamente em 2 segundos.");
          return;
        }
        const [expMonth, expYearRaw] = cardExpiry.split("/").map((s) => s.trim());
        const expYear = expYearRaw && expYearRaw.length === 2 ? `20${expYearRaw}` : expYearRaw;
        const mp = new mpGlobal(mpPublicKey, { locale: "pt-BR" });
        if (cardDigits.length >= 6) {
          try {
            const pm = await mp.getPaymentMethods({ bin: cardDigits.slice(0, 6) });
            const first = pm.results?.[0];
            if (first?.id) paymentMethodId = first.id;
            if (first?.issuer?.id) issuerId = String(first.issuer.id);
          } catch {
            // fallback to prefix
          }
        }
        const tok = await mp.createCardToken({
          cardNumber: cardDigits,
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
        setError(
          data.error || "Pagamento recusado pela operadora. Confira os dados ou prefira PIX."
        );
        return;
      }
      setApprovedAmountCents(parsedCents);
    } catch {
      setError("Não foi possível concluir o pagamento no cartão. Confira número, validade e CPF.");
    } finally {
      setLoading(false);
    }
  }

  const remainingText =
    daysRemaining > 0
      ? `${daysRemaining} dia(s) restante(s)`
      : graceDaysRemaining > 0
      ? `${graceDaysRemaining} dia(s) de carência`
      : "Streaming aguardando apoio";

  const lateralSummary = (
    <div className="space-y-5">
      <div className="space-y-1">
        <div className="wihub-kicker">
          <span className="wihub-dot" />
          <span>
            {statusLabel} · {remainingText}
          </span>
        </div>
        <p className="text-[12.5px] text-[#f7f5ea]/48">{userEmail}</p>
      </div>

      <h2 className="wihub-heading text-[22px] sm:text-[26px] font-bold text-[#f7f5ea]">
        {economy.headline}
      </h2>

      {/* Comparativo editorial aberto separado apenas por hairline (ZERO caixa!) */}
      <div className="border-t border-[#f7f5ea]/14 pt-4 space-y-1.5">
        <p className="text-[11px] font-semibold uppercase tracking-[0.1em] text-[#ddf477]">
          Assinaturas separadas no mercado
        </p>
        <p className="wihub-tabular text-[28px] sm:text-[32px] font-extrabold tracking-tight text-[#f7f5ea]">
          R$ {economy.estimatedMarketMinBrl} – {economy.estimatedMarketMaxBrl}
          <span className="ml-1.5 text-[14px] font-normal text-[#f7f5ea]/52">/ mês</span>
        </p>
        <p className="text-[13px] leading-[1.55] text-[#f7f5ea]/62">{economy.comparisonLine}</p>
      </div>
    </div>
  );

  return (
    <EditorialSplitLayout
      wallpaperSrc="/images/wallpapers/night_spiral.webp"
      wallpaperLabel="Espiral Petróleo"
      activeNav="apoiar"
      isLoggedIn={true}
      asideContent={lateralSummary}
    >
      {mpPublicKey && !sandboxMode && (
        <Script src="https://sdk.mercadopago.com/js/v2" strategy="afterInteractive" />
      )}

      {approvedAmountCents !== null ? (
        <div className="space-y-7 wihub-enter-1">
          <div className="flex h-11 w-11 items-center justify-center rounded-full bg-[#ddf477] text-[#081413]">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.8" className="h-5 w-5">
              <path strokeLinecap="round" strokeLinejoin="round" d="m5 13 4 4L19 7" />
            </svg>
          </div>

          <div className="space-y-2.5">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>Apoio confirmado</span>
            </div>
            <h1 className="wihub-heading text-[32px] font-bold text-[#f7f5ea]">
              Muito obrigado pelo seu apoio.
            </h1>
            <p className="text-[15px] leading-[1.65] text-[#f7f5ea]/68">
              Sua contribuição de{" "}
              <strong className="wihub-tabular text-[#ddf477]">
                {(approvedAmountCents / 100).toLocaleString("pt-BR", {
                  style: "currency",
                  currency: "BRL",
                })}
              </strong>{" "}
              adicionou <strong className="text-[#f7f5ea]">+30 dias completos</strong> à sua conta.
              Sua TV libera automaticamente em instantes.
            </p>
          </div>

          <div className="pt-2">
            <Link href="/conta" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
              Ir para minha conta
            </Link>
          </div>
        </div>
      ) : (
        <div className="space-y-9">
          {/* Título + Valor livre em destaque tipográfico */}
          <div className="space-y-5 wihub-enter-1">
            <div className="space-y-2">
              <div className="wihub-kicker">
                <span className="wihub-dot" />
                <span>Apoio mensal · +30 dias em até 3 TVs</span>
              </div>
              <h1 className="wihub-heading text-[28px] sm:text-[34px] font-bold text-[#f7f5ea]">
                Quanto faz sentido apoiar este mês?
              </h1>
            </div>

            <div>
              <div className="flex items-baseline border-b border-[#f7f5ea]/20 pb-2 transition-colors focus-within:border-[#ddf477]">
                <span className="text-[24px] sm:text-[28px] font-bold text-[#ddf477] mr-3 select-none">
                  R$
                </span>
                <input
                  id="support-amount"
                  type="text"
                  inputMode="decimal"
                  aria-label="Valor do apoio em reais"
                  placeholder="1,00"
                  value={amountInput}
                  onBlur={() => setAmountTouched(true)}
                  onChange={(e) => {
                    setAmountInput(e.target.value.replace(/[^0-9.,]/g, ""));
                    setPixState(null);
                    if (error) setError("");
                  }}
                  className="wihub-tabular w-full bg-transparent text-[40px] sm:text-[48px] font-extrabold leading-none tracking-tight text-[#f7f5ea] placeholder:text-[#f7f5ea]/20 outline-none"
                />
              </div>

              <div className="mt-2.5 flex items-center justify-between text-[12.5px]">
                <span className="text-[#f7f5ea]/50">
                  Sem valor sugerido — qualquer quantia a partir de R$ 1,00.
                </span>
                {amountTouched && amountInput.length > 0 && !isAmountValid && (
                  <span className="text-[#ff8a8a] shrink-0 ml-2">Mínimo R$ 1,00</span>
                )}
              </div>
            </div>
          </div>

          {/* Seletor PIX / Cartão com traço Lima deslizante (ZERO pílulas) */}
          <div className="wihub-enter-2">
            <div className="relative grid grid-cols-2 border-b border-[#f7f5ea]/12">
              <button
                type="button"
                onClick={() => switchMethod("pix")}
                className={`py-3 text-left text-[14px] font-semibold transition-colors cursor-pointer ${
                  tab === "pix" ? "text-[#f7f5ea]" : "text-[#f7f5ea]/45 hover:text-[#f7f5ea]/75"
                }`}
              >
                PIX instantâneo
              </button>
              <button
                type="button"
                onClick={() => switchMethod("card")}
                className={`py-3 text-left text-[14px] font-semibold transition-colors cursor-pointer ${
                  tab === "card" ? "text-[#f7f5ea]" : "text-[#f7f5ea]/45 hover:text-[#f7f5ea]/75"
                }`}
              >
                Cartão de crédito
              </button>
              <span
                aria-hidden="true"
                className="pointer-events-none absolute -bottom-[1px] left-0 h-[2px] w-1/2 bg-[#ddf477] transition-transform duration-200 ease-[cubic-bezier(0.23,1,0.32,1)]"
                style={{ transform: tab === "pix" ? "translateX(0%)" : "translateX(100%)" }}
              />
            </div>

            <div data-swapping={swappingTab} className="wihub-swap-stage pt-7">
              {tab === "pix" && !pixState && (
                <form onSubmit={handleCreatePix} className="space-y-4">
                  <p className="text-[13.5px] leading-[1.6] text-[#f7f5ea]/60">
                    Gera o QR Code e o código Copia e Cola na hora. Se você renovar antes do prazo
                    atual terminar, os +30 dias são somados ao restante.
                  </p>
                  <button
                    type="submit"
                    disabled={loading || !isAmountValid}
                    className="wihub-btn-primary w-full py-3.5 text-[15px]"
                  >
                    {loading ? "Gerando PIX..." : "Gerar código PIX"}
                  </button>
                </form>
              )}

              {tab === "pix" && pixState && (
                <div className="space-y-6 wihub-enter-1">
                  <div className="flex flex-col sm:flex-row items-start sm:items-center gap-6">
                    {pixState.qrCodeBase64 && (
                      <div className="h-44 w-44 shrink-0 overflow-hidden rounded-[12px] bg-[#f7f5ea] p-2.5">
                        {/* eslint-disable-next-line @next/next/no-img-element */}
                        <img
                          src={`data:image/png;base64,${pixState.qrCodeBase64}`}
                          alt="QR Code PIX"
                          className="h-full w-full block"
                        />
                      </div>
                    )}

                    <div className="space-y-2">
                      <p className="wihub-tabular text-[22px] font-bold text-[#f7f5ea]">
                        {(pixState.amountCents / 100).toLocaleString("pt-BR", {
                          style: "currency",
                          currency: "BRL",
                        })}
                      </p>
                      <p className="text-[13.5px] leading-[1.55] text-[#f7f5ea]/64">
                        Pague no aplicativo do seu banco. Esta tela detecta a confirmação sozinha e
                        libera sua TV em segundos.
                      </p>
                    </div>
                  </div>

                  <div className="space-y-2">
                    <label htmlFor="pix-copy" className="text-[12px] font-medium text-[#f7f5ea]/55">
                      PIX Copia e Cola
                    </label>
                    <div className="flex items-end gap-3">
                      <input
                        id="pix-copy"
                        type="text"
                        readOnly
                        value={pixState.qrCodeCopyPaste}
                        className="wihub-input-line font-mono text-[12.5px] text-[#f7f5ea]/80"
                      />
                      <button
                        type="button"
                        onClick={() => {
                          navigator.clipboard?.writeText(pixState.qrCodeCopyPaste);
                          setCopied(true);
                          window.setTimeout(() => setCopied(false), 2200);
                        }}
                        className="wihub-btn-primary shrink-0 px-4 py-2.5 text-[13px]"
                      >
                        {copied ? "✓ Copiado" : "Copiar"}
                      </button>
                    </div>
                  </div>

                  {pixState.isSandbox && (
                    <button
                      type="button"
                      disabled={loading}
                      onClick={() => void handleSimulateSandboxPix()}
                      className="wihub-btn-ghost w-full py-2.5 text-xs text-[#ddf477]"
                    >
                      [Sandbox] Simular confirmação do PIX
                    </button>
                  )}
                </div>
              )}

              {tab === "card" && (
                <form onSubmit={handleCardSubmit} className="space-y-6">
                  {sandboxMode && (
                    <p className="border-l-2 border-[#ddf477] pl-3.5 text-xs text-[#f7f5ea]/75">
                      Ambiente sandbox ativo: a cobrança será simulada sem debitar cartão real.
                    </p>
                  )}

                  <div>
                    <div className="flex items-center justify-between">
                      <label htmlFor="cc-num" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                        Número do cartão
                      </label>
                      {brandLabel && (
                        <span className="text-[11px] font-bold tracking-[0.08em] text-[#ddf477]">
                          {brandLabel}
                        </span>
                      )}
                    </div>
                    <input
                      id="cc-num"
                      type="text"
                      inputMode="numeric"
                      autoComplete="cc-number"
                      required={!sandboxMode}
                      placeholder="0000 0000 0000 0000"
                      value={cardNumber}
                      onChange={(e) => setCardNumber(formatCardNumber(e.target.value))}
                      className="wihub-input-line wihub-tabular"
                    />
                  </div>

                  <div>
                    <label htmlFor="cc-name" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                      Nome impresso no cartão
                    </label>
                    <input
                      id="cc-name"
                      type="text"
                      autoComplete="cc-name"
                      required={!sandboxMode}
                      placeholder="COMO ESTÁ NO CARTÃO"
                      value={cardHolder}
                      onChange={(e) => setCardHolder(e.target.value.toUpperCase())}
                      className="wihub-input-line"
                    />
                  </div>

                  <div className="grid grid-cols-3 gap-5">
                    <div>
                      <label htmlFor="cc-exp" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                        Validade
                      </label>
                      <input
                        id="cc-exp"
                        type="text"
                        inputMode="numeric"
                        autoComplete="cc-exp"
                        required={!sandboxMode}
                        placeholder="MM/AA"
                        value={cardExpiry}
                        onChange={(e) => setCardExpiry(formatExpiry(e.target.value))}
                        className="wihub-input-line wihub-tabular"
                      />
                    </div>
                    <div>
                      <label htmlFor="cc-cvv" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                        CVV
                      </label>
                      <input
                        id="cc-cvv"
                        type="text"
                        inputMode="numeric"
                        autoComplete="cc-csc"
                        required={!sandboxMode}
                        placeholder="123"
                        value={cardCvv}
                        onChange={(e) => setCardCvv(e.target.value.replace(/\D/g, "").slice(0, 4))}
                        className="wihub-input-line wihub-tabular"
                      />
                    </div>
                    <div>
                      <label htmlFor="cc-cpf" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                        CPF do titular
                      </label>
                      <input
                        id="cc-cpf"
                        type="text"
                        inputMode="numeric"
                        required={!sandboxMode}
                        placeholder="000.000.000-00"
                        value={cardCpf}
                        onChange={(e) => setCardCpf(formatCpf(e.target.value))}
                        className="wihub-input-line wihub-tabular"
                      />
                    </div>
                  </div>

                  {/* Switch nativo aberto separado por hairline (igual ao app web local) */}
                  <div className="flex items-center justify-between gap-4 border-y border-[#f7f5ea]/10 py-4">
                    <div>
                      <p className={`text-[14px] font-medium ${canRecur ? "text-[#f7f5ea]" : "text-[#f7f5ea]/42"}`}>
                        Renovar automaticamente todo mês
                      </p>
                      <p className="text-[12px] text-[#f7f5ea]/46 mt-0.5">
                        {canRecur
                          ? "Cancele com 1 clique quando quiser em Minha conta."
                          : "Disponível para valores a partir de R$ 5,00 no cartão."}
                      </p>
                    </div>
                    <label className="wihub-switch" aria-label="Renovar automaticamente todo mês">
                      <input
                        type="checkbox"
                        checked={recurring}
                        disabled={!canRecur}
                        onChange={(e) => setRecurring(e.target.checked)}
                      />
                      <span className="wihub-switch-track" />
                    </label>
                  </div>

                  <button
                    type="submit"
                    disabled={loading || !isAmountValid}
                    className="wihub-btn-primary w-full py-3.5 text-[15px]"
                  >
                    {loading
                      ? "Processando..."
                      : recurring
                      ? "Ativar apoio mensal recorrente"
                      : "Confirmar apoio de 30 dias"}
                  </button>
                </form>
              )}
            </div>
          </div>

          {error && (
            <p role="alert" className="border-l-2 border-[#ff8a8a] pl-3.5 text-[13.5px] text-[#ff9e9e]">
              {error}
            </p>
          )}
        </div>
      )}
    </EditorialSplitLayout>
  );
}
