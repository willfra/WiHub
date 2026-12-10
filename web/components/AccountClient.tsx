"use client";

import { useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";

interface AccountClientProps {
  userEmail: string;
  statusLabel: string;
  daysRemaining: number;
  graceDaysRemaining: number;
  activeUntilIso: string | null;
  autoRenewEnabled: boolean;
  autoRenewAmountCents: number | null;
  maxDevices: number;
  devices: Array<{
    id: string;
    device_name: string;
    app_version: string;
    last_seen_at: string;
  }>;
  payments: Array<{
    id: string;
    method: string;
    amount_cents: number;
    status: string;
    days_granted: number;
    created_at: string;
  }>;
}

export function AccountClient(props: AccountClientProps) {
  const router = useRouter();
  const [devices, setDevices] = useState(props.devices);
  const [autoRenew, setAutoRenew] = useState(props.autoRenewEnabled);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [confirmUnlinkId, setConfirmUnlinkId] = useState<string | null>(null);

  async function unlinkDevice(id: string) {
    setBusyId(id);
    try {
      const res = await fetch(`/api/account/devices/${id}`, { method: "DELETE" });
      if (res.ok) {
        setDevices((prev) => prev.filter((d) => d.id !== id));
        setConfirmUnlinkId(null);
      }
    } finally {
      setBusyId(null);
    }
  }

  async function cancelAutoRenew() {
    setBusyId("cancel-sub");
    try {
      const res = await fetch("/api/account/subscription/cancel", { method: "POST" });
      if (res.ok) setAutoRenew(false);
    } finally {
      setBusyId(null);
    }
  }

  async function handleLogout() {
    await fetch("/api/auth/logout", { method: "POST" });
    router.push("/");
    router.refresh();
  }

  const headlineText =
    props.daysRemaining >= 9000
      ? "Acesso vitalício liberado"
      : props.daysRemaining > 0
      ? `${props.daysRemaining} ${props.daysRemaining === 1 ? "dia ativo" : "dias ativos"}`
      : props.graceDaysRemaining > 0
      ? `${props.graceDaysRemaining} ${props.graceDaysRemaining === 1 ? "dia de carência" : "dias de carência"}`
      : "Streaming aguardando apoio";

  return (
    <div className="relative">
      {/* Fotografia atmosférica sutil no topo sem borda de caixa */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute inset-x-0 -top-16 h-[380px] overflow-hidden opacity-35"
      >
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img
          src="/images/wallpapers/night_silk_wave.webp"
          alt=""
          className="h-full w-full object-cover wihub-feather-ambient"
        />
      </div>

      <div className="relative mx-auto max-w-[1040px] px-6 pt-8 pb-16 sm:px-10">
        {/* ================= CABEÇALHO EDITORIAL ABERTO ================= */}
        <section className="pb-12 wihub-enter-1">
          <div className="flex flex-wrap items-center justify-between gap-4">
            <div className="wihub-kicker">
              <span className="wihub-dot" />
              <span>{props.statusLabel}</span>
            </div>

            <button
              type="button"
              onClick={() => void handleLogout()}
              className="text-[13px] font-medium text-[#f7f5ea]/48 hover:text-[#f7f5ea] transition-colors cursor-pointer"
            >
              Sair da conta
            </button>
          </div>

          <h1 className="wihub-display wihub-tabular mt-4 text-[36px] sm:text-[48px] font-bold text-[#f7f5ea]">
            {headlineText}
          </h1>

          <p className="mt-2 text-[15px] text-[#f7f5ea]/60">
            {props.userEmail}
            {props.activeUntilIso && props.daysRemaining < 9000 && (
              <>
                {" "}
                · válido até{" "}
                <span className="wihub-tabular text-[#f7f5ea]/82">
                  {new Date(props.activeUntilIso).toLocaleDateString("pt-BR")}
                </span>
              </>
            )}
          </p>

          <div className="mt-8 flex flex-wrap items-center gap-6">
            <Link href="/apoiar" className="wihub-btn-primary px-6 py-3.5 text-[14.5px]">
              Apoiar +30 dias
            </Link>
            <Link href="/ativar" className="wihub-link-arrow text-[14.5px]">
              <span>Conectar nova TV</span>
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
              </svg>
            </Link>
          </div>
        </section>

        {/* ================= RENOVAÇÃO AUTOMÁTICA (SE ATIVA) ================= */}
        {autoRenew && props.autoRenewAmountCents && (
          <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-2">
            <div>
              <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
                Renovação mensal
              </h2>
            </div>
            <div className="flex flex-wrap items-center justify-between gap-4">
              <div>
                <p className="text-[15.5px] font-semibold text-[#f7f5ea]">
                  Ativa no cartão ·{" "}
                  <span className="wihub-tabular text-[#ddf477]">
                    {(props.autoRenewAmountCents / 100).toLocaleString("pt-BR", {
                      style: "currency",
                      currency: "BRL",
                    })}
                  </span>{" "}
                  por mês
                </p>
                <p className="mt-0.5 text-[13px] text-[#f7f5ea]/52">
                  Se cancelar, você continua usando normalmente todos os dias já liberados.
                </p>
              </div>

              <button
                type="button"
                disabled={busyId === "cancel-sub"}
                onClick={() => void cancelAutoRenew()}
                className="text-[13.5px] font-medium text-[#ff8a8a] hover:opacity-80 transition-opacity cursor-pointer"
              >
                {busyId === "cancel-sub" ? "Cancelando..." : "Cancelar renovação"}
              </button>
            </div>
          </section>
        )}

        {/* ================= DISPOSITIVOS VINCULADOS ================= */}
        <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-2">
          <div className="space-y-1.5">
            <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
              TVs conectadas
            </h2>
            <p className="wihub-tabular text-[13px] text-[#f7f5ea]/42">
              {devices.length} de {props.maxDevices} utilizadas
            </p>
          </div>

          <div>
            {devices.length === 0 ? (
              <div className="space-y-3">
                <p className="text-[15px] text-[#f7f5ea]/62">
                  Nenhuma TV vinculada a esta conta no momento.
                </p>
                <Link href="/ativar" className="wihub-link-arrow text-[14px]">
                  <span>Digitar código WIH-XXXX da TV</span>
                  <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-4 w-4">
                    <path strokeLinecap="round" strokeLinejoin="round" d="M4 10h12m0 0-4.5-4.5M16 10l-4.5 4.5" />
                  </svg>
                </Link>
              </div>
            ) : (
              <div className="divide-y divide-[#f7f5ea]/10 border-b border-[#f7f5ea]/10">
                {devices.map((d) => {
                  const armed = confirmUnlinkId === d.id;
                  return (
                    <div
                      key={d.id}
                      className="flex items-center justify-between gap-4 py-4 first:pt-0"
                    >
                      <div>
                        <p className="text-[15.5px] font-medium text-[#f7f5ea]">{d.device_name}</p>
                        <p className="wihub-tabular mt-0.5 text-[12.5px] text-[#f7f5ea]/45">
                          {d.app_version ? `WiHub v${d.app_version} · ` : ""}
                          Último acesso em {new Date(d.last_seen_at).toLocaleDateString("pt-BR")}
                        </p>
                      </div>

                      {armed ? (
                        <div className="flex items-center gap-4 shrink-0">
                          <button
                            type="button"
                            onClick={() => setConfirmUnlinkId(null)}
                            className="text-[12.5px] text-[#f7f5ea]/50 hover:text-[#f7f5ea] cursor-pointer"
                          >
                            Manter
                          </button>
                          <button
                            type="button"
                            disabled={busyId === d.id}
                            onClick={() => void unlinkDevice(d.id)}
                            className="text-[13px] font-semibold text-[#ff8a8a] hover:opacity-80 cursor-pointer"
                          >
                            {busyId === d.id ? "Removendo..." : "Confirmar remoção"}
                          </button>
                        </div>
                      ) : (
                        <button
                          type="button"
                          onClick={() => setConfirmUnlinkId(d.id)}
                          className="text-[13px] font-medium text-[#f7f5ea]/48 hover:text-[#ff8a8a] transition-colors cursor-pointer shrink-0"
                        >
                          Desvincular
                        </button>
                      )}
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </section>

        {/* ================= HISTÓRICO DE APOIOS ================= */}
        <section className="grid gap-6 border-t border-[#f7f5ea]/10 py-10 lg:grid-cols-[260px_1fr] wihub-enter-3">
          <div className="space-y-1.5">
            <h2 className="text-[13px] font-semibold uppercase tracking-[0.09em] text-[#f7f5ea]/55">
              Histórico de apoios
            </h2>
            <p className="text-[13px] text-[#f7f5ea]/42">Contribuições registradas</p>
          </div>

          <div>
            {props.payments.length === 0 ? (
              <p className="text-[15px] text-[#f7f5ea]/55">
                Nenhuma contribuição registrada ainda.
              </p>
            ) : (
              <div className="divide-y divide-[#f7f5ea]/10 border-b border-[#f7f5ea]/10">
                {props.payments.map((p) => {
                  const statusText =
                    p.status === "approved"
                      ? "Confirmado"
                      : p.status === "pending"
                      ? "Aguardando"
                      : "Não concluído";
                  const dotColor =
                    p.status === "approved"
                      ? "bg-[#ddf477]"
                      : p.status === "pending"
                      ? "bg-amber-300"
                      : "bg-[#ff8a8a]";

                  return (
                    <div
                      key={p.id}
                      className="flex items-center justify-between gap-4 py-4 first:pt-0"
                    >
                      <div>
                        <p className="wihub-tabular text-[15.5px] font-semibold text-[#f7f5ea]">
                          {(p.amount_cents / 100).toLocaleString("pt-BR", {
                            style: "currency",
                            currency: "BRL",
                          })}
                          <span className="ml-2 font-normal text-[#f7f5ea]/52">
                            via{" "}
                            {p.method === "pix"
                              ? "PIX"
                              : p.method === "card_recurring"
                              ? "Cartão recorrente"
                              : "Cartão"}
                          </span>
                        </p>
                        <p className="wihub-tabular mt-0.5 text-[12.5px] text-[#f7f5ea]/44">
                          {new Date(p.created_at).toLocaleDateString("pt-BR")} · +{p.days_granted} dias
                        </p>
                      </div>

                      <span className="inline-flex items-center gap-2 text-[12.5px] font-medium text-[#f7f5ea]/75 shrink-0">
                        <span className={`h-1.5 w-1.5 rounded-full ${dotColor}`} />
                        {statusText}
                      </span>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </section>
      </div>
    </div>
  );
}
