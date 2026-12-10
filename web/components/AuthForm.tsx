"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";

interface AuthFormProps {
  nextPath?: string;
  onAuthenticated?: () => void;
  compact?: boolean;
}

export function AuthForm({ nextPath = "/conta", onAuthenticated, compact = false }: AuthFormProps) {
  const router = useRouter();
  const [step, setStep] = useState<"email" | "otp">("email");
  const [email, setEmail] = useState("");
  const [code, setCode] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [info, setInfo] = useState("");
  const [devCode, setDevCode] = useState<string | null>(null);

  async function handleRequestOtp(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    setInfo("");
    setDevCode(null);
    setLoading(true);
    try {
      const res = await fetch("/api/auth/otp/request", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string; devCode?: string };
      if (!res.ok) {
        setError(data.error || "Não foi possível enviar o código.");
        return;
      }
      setStep("otp");
      setInfo(`Enviamos um código de 6 dígitos para ${email}.`);
      if (data.devCode) setDevCode(data.devCode);
    } catch {
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  async function handleVerifyOtp(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    setLoading(true);
    try {
      const res = await fetch("/api/auth/otp/verify", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email, code }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string };
      if (!res.ok) {
        setError(data.error || "Código incorreto.");
        return;
      }
      if (onAuthenticated) {
        onAuthenticated();
      } else {
        router.push(nextPath);
        router.refresh();
      }
    } catch {
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  return (
    <div className={compact ? "space-y-4" : "wihub-card mx-auto max-w-md p-6 sm:p-8 space-y-5"}>
      <div className="space-y-1">
        <h2 className="text-xl sm:text-2xl font-extrabold text-[#f7f5ea]">
          {step === "email" ? "Entre ou crie sua conta" : "Digite o código recebido"}
        </h2>
        <p className="text-sm text-[#f7f5ea]/70">
          {step === "email"
            ? "Sem senhas para decorar — use sua conta Google ou receba um código de 6 dígitos no e-mail."
            : info}
        </p>
      </div>

      {step === "email" && (
        <>
          <a
            href={`/api/auth/google?next=${encodeURIComponent(nextPath)}`}
            className="wihub-btn-ghost flex w-full items-center justify-center gap-2.5 py-3 text-sm font-semibold"
          >
            <span>Continuar com Google</span>
          </a>

          <div className="flex items-center gap-3 text-xs text-[#f7f5ea]/45">
            <span className="h-px flex-1 bg-[#f7f5ea]/15" />
            <span>ou com seu e-mail</span>
            <span className="h-px flex-1 bg-[#f7f5ea]/15" />
          </div>

          <form onSubmit={handleRequestOtp} className="space-y-3">
            <label className="block text-xs font-semibold text-[#f7f5ea]/80">
              E-mail
              <input
                type="email"
                required
                autoComplete="email"
                placeholder="voce@exemplo.com"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                className="wihub-input mt-1.5"
              />
            </label>
            <button type="submit" disabled={loading} className="wihub-btn-primary w-full py-3 text-sm">
              {loading ? "Enviando código..." : "Receber código de 6 dígitos"}
            </button>
          </form>
        </>
      )}

      {step === "otp" && (
        <form onSubmit={handleVerifyOtp} className="space-y-3">
          {devCode && (
            <div className="rounded-xl border border-[#ddf477]/40 bg-[#ddf477]/10 px-3.5 py-2.5 text-xs text-[#ddf477]">
              Modo desenvolvimento (sem e-mail configurado): seu código é{" "}
              <strong className="tracking-widest text-sm">{devCode}</strong>
            </div>
          )}

          <label className="block text-xs font-semibold text-[#f7f5ea]/80">
            Código de 6 dígitos
            <input
              type="text"
              inputMode="numeric"
              maxLength={6}
              required
              autoFocus
              placeholder="000000"
              value={code}
              onChange={(e) => setCode(e.target.value.replace(/\D/g, ""))}
              className="wihub-input mt-1.5 text-center text-2xl font-bold tracking-[0.35em]"
            />
          </label>
          <button
            type="submit"
            disabled={loading || code.length !== 6}
            className="wihub-btn-primary w-full py-3 text-sm"
          >
            {loading ? "Verificando..." : "Confirmar e entrar"}
          </button>
          <button
            type="button"
            onClick={() => {
              setStep("email");
              setCode("");
              setError("");
            }}
            className="w-full py-2 text-xs text-[#f7f5ea]/65 hover:text-[#f7f5ea]"
          >
            Trocar e-mail ou reenviar código
          </button>
        </form>
      )}

      {error && (
        <p className="rounded-xl border border-red-400/35 bg-red-500/15 px-3.5 py-2.5 text-xs text-red-200">
          {error}
        </p>
      )}
    </div>
  );
}
