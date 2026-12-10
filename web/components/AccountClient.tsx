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

  async function unlinkDevice(id: string) {
    setBusyId(id);
    try {
      const res = await fetch(`/api/account/devices/${id}`, { method: "DELETE" });
      if (res.ok) {
        setDevices((prev) => prev.filter((d) => d.id !== id));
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

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <p className="text-xs font-bold uppercase tracking-wider text-[#ddf477]">Conta WiHub</p>
          <h1 className="text-2xl sm:text-3xl font-black">{props.userEmail}</h1>
        </div>
        <div className="flex gap-2.5">
          <Link href="/ativar" className="wihub-btn-ghost px-4 py-2 text-xs font-semibold">
            + Ativar nova TV
          </Link>
          <button type="button" onClick={handleLogout} className="wihub-btn-ghost px-4 py-2 text-xs">
            Sair
          </button>
        </div>
      </div>

      {/* Status do Plano */}
      <div className="wihub-card p-6 flex flex-col sm:flex-row sm:items-center sm:justify-between gap-4">
        <div className="space-y-1">
          <span className="inline-block rounded-full bg-[#ddf477]/15 border border-[#ddf477]/35 px-3 py-0.5 text-xs font-bold text-[#ddf477]">
            {props.statusLabel}
          </span>
          <p className="text-lg font-extrabold">
            {props.daysRemaining > 0
              ? `${props.daysRemaining} dia(s) restante(s)`
              : props.graceDaysRemaining > 0
              ? `Em carência — restam ${props.graceDaysRemaining} dia(s)`
              : "Zona de streaming pausada até o próximo apoio"}
          </p>
          {props.activeUntilIso && (
            <p className="text-xs text-[#f7f5ea]/60">
              Válido até {new Date(props.activeUntilIso).toLocaleDateString("pt-BR")}
            </p>
          )}
          {autoRenew && props.autoRenewAmountCents && (
            <div className="pt-1 flex items-center gap-3 text-xs text-[#ddf477]">
              <span>
                Renovação automática ativa (
                {(props.autoRenewAmountCents / 100).toLocaleString("pt-BR", {
                  style: "currency",
                  currency: "BRL",
                })}
                /mês)
              </span>
              <button
                type="button"
                disabled={busyId === "cancel-sub"}
                onClick={cancelAutoRenew}
                className="underline text-[#f7f5ea]/75 hover:text-red-300"
              >
                Cancelar renovação
              </button>
            </div>
          )}
        </div>

        <Link href="/apoiar" className="wihub-btn-primary px-6 py-3 text-sm text-center">
          Apoiar / Renovar (+30 dias)
        </Link>
      </div>

      {/* TVs Vinculadas */}
      <div className="wihub-card p-6 space-y-4">
        <div className="flex items-center justify-between">
          <h2 className="text-lg font-bold">
            TVs conectadas ({devices.length} / {props.maxDevices})
          </h2>
          <Link href="/ativar" className="text-xs font-semibold text-[#ddf477] hover:underline">
            Conectar outra TV
          </Link>
        </div>

        {devices.length === 0 ? (
          <p className="text-sm text-[#f7f5ea]/65">
            Nenhuma TV vinculada ainda. Abra o WiHub na sua TV e escaneie o QR Code de ativação.
          </p>
        ) : (
          <div className="divide-y divide-[#f7f5ea]/10">
            {devices.map((d) => (
              <div key={d.id} className="flex items-center justify-between py-3 gap-4">
                <div>
                  <p className="font-semibold text-sm">{d.device_name}</p>
                  <p className="text-xs text-[#f7f5ea]/55">
                    {d.app_version ? `v${d.app_version} · ` : ""}
                    Último acesso em {new Date(d.last_seen_at).toLocaleDateString("pt-BR")}
                  </p>
                </div>
                <button
                  type="button"
                  disabled={busyId === d.id}
                  onClick={() => unlinkDevice(d.id)}
                  className="wihub-btn-ghost px-3 py-1.5 text-xs hover:text-red-300"
                >
                  {busyId === d.id ? "Removendo..." : "Desvincular"}
                </button>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Histórico de Apoios */}
      <div className="wihub-card p-6 space-y-4">
        <h2 className="text-lg font-bold">Histórico de apoios</h2>
        {props.payments.length === 0 ? (
          <p className="text-sm text-[#f7f5ea]/65">Nenhum apoio registrado ainda.</p>
        ) : (
          <div className="divide-y divide-[#f7f5ea]/10 text-sm">
            {props.payments.map((p) => (
              <div key={p.id} className="flex items-center justify-between py-2.5">
                <div>
                  <p className="font-semibold">
                    {(p.amount_cents / 100).toLocaleString("pt-BR", {
                      style: "currency",
                      currency: "BRL",
                    })}{" "}
                    ·{" "}
                    {p.method === "pix"
                      ? "PIX"
                      : p.method === "card_recurring"
                      ? "Cartão (recorrente)"
                      : "Cartão (avulso)"}
                  </p>
                  <p className="text-xs text-[#f7f5ea]/55">
                    {new Date(p.created_at).toLocaleDateString("pt-BR")} · +{p.days_granted} dias
                  </p>
                </div>
                <span
                  className={`rounded-full px-2.5 py-0.5 text-xs font-bold ${
                    p.status === "approved"
                      ? "bg-[#ddf477]/15 text-[#ddf477]"
                      : p.status === "pending"
                      ? "bg-amber-400/15 text-amber-200"
                      : "bg-red-500/15 text-red-200"
                  }`}
                >
                  {p.status === "approved" ? "Confirmado" : p.status === "pending" ? "Pendente" : "Recusado"}
                </span>
              </div>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
