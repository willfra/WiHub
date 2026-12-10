"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";

interface AuthFormProps {
  nextPath?: string;
  onAuthenticated?: () => void;
  eyebrow?: string;
  heading?: string;
  subheading?: string;
}

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

export function AuthForm({
  nextPath = "/conta",
  onAuthenticated,
  eyebrow = "Acesso sem senha",
  heading = "Entre ou crie sua conta",
  subheading = "Use sua conta Google em um toque ou receba um código descartável de 6 dígitos no e-mail.",
}: AuthFormProps) {
  const router = useRouter();
  const [step, setStep] = useState<"email" | "otp">("email");
  const [swapping, setSwapping] = useState(false);
  const [email, setEmail] = useState("");
  const [emailTouched, setEmailTouched] = useState(false);
  const [code, setCode] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [devCode, setDevCode] = useState<string | null>(null);

  const emailClean = email.trim();
  const isEmailValid = EMAIL_RE.test(emailClean);

  function transitionStep(target: "email" | "otp") {
    setSwapping(true);
    window.setTimeout(() => {
      setStep(target);
      setSwapping(false);
    }, 110);
  }

  async function handleRequestOtp(e: React.FormEvent) {
    e.preventDefault();
    setEmailTouched(true);
    setError("");
    if (!isEmailValid) {
      setError("Confira o formato do e-mail (ex.: nome@dominio.com).");
      return;
    }
    setDevCode(null);
    setLoading(true);
    try {
      const res = await fetch("/api/auth/otp/request", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: emailClean }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string; devCode?: string };
      if (!res.ok) {
        setError(data.error || "Não foi possível enviar o código.");
        return;
      }
      if (data.devCode) setDevCode(data.devCode);
      transitionStep("otp");
    } catch {
      setError("Sem resposta do servidor. Verifique sua conexão e tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  async function submitOtpCode(rawDigits: string) {
    if (rawDigits.length !== 6 || loading) return;
    setError("");
    setLoading(true);
    try {
      const res = await fetch("/api/auth/otp/verify", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: emailClean, code: rawDigits }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string };
      if (!res.ok) {
        setError(data.error || "Código inválido ou expirado. Confira os 6 números.");
        return;
      }
      if (onAuthenticated) {
        onAuthenticated();
      } else {
        router.push(nextPath);
        router.refresh();
      }
    } catch {
      setError("Erro de conexão ao validar o código.");
    } finally {
      setLoading(false);
    }
  }

  function handleOtpInputChange(raw: string) {
    const digits = raw.replace(/\D/g, "").slice(0, 6);
    setCode(digits);
    setError("");
    if (digits.length === 6) {
      void submitOtpCode(digits);
    }
  }

  return (
    <div data-swapping={swapping} className="wihub-swap-stage space-y-8">
      <div className="space-y-3 wihub-enter-1">
        <div className="wihub-kicker">
          <span className="wihub-dot" />
          <span>{step === "email" ? eyebrow : "Verificação"}</span>
        </div>

        <h1 className="wihub-heading text-[30px] sm:text-[36px] font-bold text-[#f7f5ea]">
          {step === "email" ? heading : "Digite o código enviado"}
        </h1>

        <p className="text-[15px] leading-[1.6] text-[#f7f5ea]/64">
          {step === "email" ? (
            subheading
          ) : (
            <>
              Enviamos 6 números para <strong className="font-semibold text-[#f7f5ea]">{emailClean}</strong>.
              Assim que digitar o último número, o acesso entra sozinho.
            </>
          )}
        </p>
      </div>

      {step === "email" ? (
        <div className="space-y-7 wihub-enter-2">
          <a
            href={`/api/auth/google?next=${encodeURIComponent(nextPath)}`}
            className="wihub-btn-ghost w-full py-3.5 px-5 text-[14.5px]"
          >
            <svg viewBox="0 0 24 24" className="h-[18px] w-[18px] shrink-0" aria-hidden="true">
              <path
                fill="#EA4335"
                d="M12 10.2v3.9h5.4c-.24 1.26-.97 2.33-2.06 3.05l3.33 2.58c1.94-1.79 3.06-4.43 3.06-7.55 0-.73-.07-1.43-.19-2.1H12Z"
              />
              <path
                fill="#34A853"
                d="M12 22c2.77 0 5.1-.92 6.8-2.49l-3.33-2.58c-.92.62-2.1.99-3.47.99-2.67 0-4.93-1.8-5.74-4.22H2.83v2.66A10.24 10.24 0 0 0 12 22Z"
              />
              <path
                fill="#4A90E2"
                d="M6.26 13.7A6.14 6.14 0 0 1 5.94 12c0-.59.11-1.16.32-1.7V7.64H2.83A10.24 10.24 0 0 0 1.76 12c0 1.65.4 3.21 1.07 4.36l3.43-2.66Z"
              />
              <path
                fill="#FBBC05"
                d="M12 6.08c1.51 0 2.86.52 3.93 1.54l2.94-2.94C17.09 2.99 14.77 2 12 2 7.99 2 4.52 4.3 2.83 7.64l3.43 2.66C7.07 7.88 9.33 6.08 12 6.08Z"
              />
            </svg>
            <span>Continuar com Google</span>
          </a>

          <div className="flex items-center gap-4 text-[12px] text-[#f7f5ea]/38">
            <span className="h-px flex-1 bg-[#f7f5ea]/10" />
            <span>ou com seu e-mail</span>
            <span className="h-px flex-1 bg-[#f7f5ea]/10" />
          </div>

          <form onSubmit={handleRequestOtp} noValidate className="space-y-6">
            <div>
              <div className="flex items-center justify-between">
                <label htmlFor="wihub-email" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
                  Endereço de e-mail
                </label>
                {emailTouched && emailClean.length > 0 && (
                  <span
                    className={`text-[11.5px] ${
                      isEmailValid ? "text-[#ddf477]" : "text-[#ff8a8a]"
                    }`}
                  >
                    {isEmailValid ? "Formato válido" : "E-mail incompleto"}
                  </span>
                )}
              </div>
              <input
                id="wihub-email"
                type="email"
                required
                autoComplete="email"
                placeholder="voce@exemplo.com"
                value={email}
                onBlur={() => setEmailTouched(true)}
                onChange={(e) => {
                  setEmail(e.target.value);
                  if (error) setError("");
                }}
                className="wihub-input-line mt-1"
              />
            </div>

            <button
              type="submit"
              disabled={loading || !emailClean}
              className="wihub-btn-primary w-full py-3.5 text-[14.5px]"
            >
              {loading ? "Enviando código..." : "Receber código de 6 dígitos"}
            </button>
          </form>
        </div>
      ) : (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitOtpCode(code);
          }}
          className="space-y-7 wihub-enter-2"
        >
          {devCode && (
            <p className="border-l-2 border-[#ddf477] pl-3.5 text-xs text-[#f7f5ea]/80">
              Ambiente de teste: código gerado{" "}
              <strong className="wihub-tabular tracking-widest text-[#ddf477]">{devCode}</strong>
            </p>
          )}

          <div>
            <label htmlFor="wihub-otp" className="text-[12.5px] font-medium text-[#f7f5ea]/66">
              Código de 6 dígitos
            </label>
            <input
              id="wihub-otp"
              type="text"
              inputMode="numeric"
              autoComplete="one-time-code"
              maxLength={6}
              required
              autoFocus
              placeholder="000000"
              value={code}
              onChange={(e) => handleOtpInputChange(e.target.value)}
              className="wihub-input-line wihub-tabular mt-2 text-[32px] font-bold tracking-[0.38em]"
            />
          </div>

          <div className="flex flex-col gap-3">
            <button
              type="submit"
              disabled={loading || code.length !== 6}
              className="wihub-btn-primary w-full py-3.5 text-[14.5px]"
            >
              {loading ? "Validando acesso..." : "Confirmar e entrar"}
            </button>

            <button
              type="button"
              onClick={() => {
                setCode("");
                setError("");
                transitionStep("email");
              }}
              className="self-start py-1.5 text-[13px] text-[#f7f5ea]/52 hover:text-[#f7f5ea] transition-colors cursor-pointer"
            >
              ← Trocar e-mail ou reenviar código
            </button>
          </div>
        </form>
      )}

      {error && (
        <p role="alert" className="border-l-2 border-[#ff8a8a] pl-3.5 text-[13px] text-[#ff9e9e]">
          {error}
        </p>
      )}
    </div>
  );
}
