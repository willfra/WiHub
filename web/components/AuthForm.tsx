"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";

interface AuthFormProps {
  nextPath?: string;
  onAuthenticated?: () => void;
  tvCodeHint?: string;
}

type AuthMode = "login" | "register" | "otp_email" | "otp_code";

const EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/** Official 4-color Google "G" brand mark */
function GoogleOfficialIcon() {
  return (
    <svg viewBox="0 0 24 24" className="h-[19px] w-[19px] shrink-0" aria-hidden="true">
      <path
        fill="#4285F4"
        d="M23.745 12.27c0-.7-.06-1.4-.19-2.07H12v4.51h6.6c-.29 1.52-1.14 2.82-2.4 3.68v3.05h3.88c2.27-2.09 3.665-5.17 3.665-9.17Z"
      />
      <path
        fill="#34A853"
        d="M12 24c3.24 0 5.95-1.08 7.93-2.91l-3.88-3.05c-1.08.72-2.45 1.16-4.05 1.16-3.12 0-5.77-2.11-6.72-4.96H1.29v3.14C3.26 21.3 7.31 24 12 24Z"
      />
      <path
        fill="#FBBC05"
        d="M5.28 14.24c-.24-.72-.38-1.49-.38-2.24s.14-1.52.38-2.24V6.62H1.29A11.99 11.99 0 0 0 0 12c0 1.94.46 3.77 1.29 5.38l3.99-3.14Z"
      />
      <path
        fill="#EA4335"
        d="M12 4.75c1.77 0 3.35.61 4.6 1.8l3.42-3.42C17.95 1.19 15.24 0 12 0 7.31 0 3.26 2.7 1.29 6.62l3.99 3.14c.95-2.85 3.6-4.96 6.72-4.96Z"
      />
    </svg>
  );
}

export function AuthForm({ nextPath = "/conta", onAuthenticated, tvCodeHint }: AuthFormProps) {
  const router = useRouter();
  const [mode, setMode] = useState<AuthMode>("login");
  const [swapping, setSwapping] = useState(false);

  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [confirmPassword, setConfirmPassword] = useState("");
  const [showPassword, setShowPassword] = useState(false);
  const [otpCode, setOtpCode] = useState("");

  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [devCode, setDevCode] = useState<string | null>(null);

  const emailClean = email.trim();
  const isEmailValid = EMAIL_RE.test(emailClean);

  function switchMode(next: AuthMode) {
    if (next === mode) return;
    setError("");
    setSwapping(true);
    window.setTimeout(() => {
      setMode(next);
      setSwapping(false);
    }, 105);
  }

  function finishAuth() {
    if (onAuthenticated) {
      onAuthenticated();
    } else {
      router.push(nextPath);
      router.refresh();
    }
  }

  async function handlePasswordLogin(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    if (!isEmailValid) {
      setError("Informe um e-mail válido.");
      return;
    }
    if (password.length < 6) {
      setError("Informe sua senha.");
      return;
    }
    setLoading(true);
    try {
      const res = await fetch("/api/auth/login", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: emailClean, password }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string };
      if (!res.ok) {
        setError(data.error || "E-mail ou senha incorretos.");
        return;
      }
      finishAuth();
    } catch {
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  async function handleRegister(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    if (!isEmailValid) {
      setError("Informe um e-mail válido.");
      return;
    }
    if (password.length < 6) {
      setError("A senha precisa ter pelo menos 6 caracteres.");
      return;
    }
    if (password !== confirmPassword) {
      setError("As senhas não coincidem.");
      return;
    }
    setLoading(true);
    try {
      const res = await fetch("/api/auth/register", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: emailClean, password }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string };
      if (!res.ok) {
        setError(data.error || "Não foi possível criar a conta.");
        return;
      }
      finishAuth();
    } catch {
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  async function handleRequestOtp(e: React.FormEvent) {
    e.preventDefault();
    setError("");
    if (!isEmailValid) {
      setError("Informe um e-mail válido.");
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
      switchMode("otp_code");
    } catch {
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  async function submitOtp(digits: string) {
    if (digits.length !== 6 || loading) return;
    setError("");
    setLoading(true);
    try {
      const res = await fetch("/api/auth/otp/verify", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ email: emailClean, code: digits }),
      });
      const data = (await res.json()) as { ok?: boolean; error?: string };
      if (!res.ok) {
        setError(data.error || "Código inválido ou expirado.");
        return;
      }
      finishAuth();
    } catch {
      setError("Erro de conexão. Tente novamente.");
    } finally {
      setLoading(false);
    }
  }

  const title =
    mode === "login"
      ? "Entrar"
      : mode === "register"
      ? "Criar conta"
      : mode === "otp_email"
      ? "Entrar por código"
      : "Digite o código";

  return (
    <div data-swapping={swapping} className="wihub-swap-stage space-y-7">
      <div className="space-y-2 wihub-enter-1">
        {tvCodeHint && (
          <p className="wihub-tabular text-[12px] font-semibold tracking-[0.14em] uppercase text-[#ddf477]">
            TV · {tvCodeHint}
          </p>
        )}
        <h1 className="wihub-heading text-[32px] sm:text-[36px] font-bold text-[#f7f5ea]">
          {title}
        </h1>
      </div>

      {/* ================= LOGIN (E-MAIL + SENHA) ================= */}
      {mode === "login" && (
        <form onSubmit={handlePasswordLogin} noValidate className="space-y-6 wihub-enter-2">
          <div>
            <label htmlFor="auth-email" className="block text-[12.5px] font-medium text-[#f7f5ea]/70">
              E-mail
            </label>
            <input
              id="auth-email"
              type="email"
              required
              autoComplete="email"
              placeholder="voce@exemplo.com"
              value={email}
              onChange={(e) => {
                setEmail(e.target.value);
                if (error) setError("");
              }}
              className="wihub-input-line mt-1"
            />
          </div>

          <div>
            <div className="flex items-center justify-between">
              <label htmlFor="auth-password" className="text-[12.5px] font-medium text-[#f7f5ea]/70">
                Senha
              </label>
              <button
                type="button"
                onClick={() => switchMode("otp_email")}
                className="text-[12px] text-[#f7f5ea]/50 hover:text-[#ddf477] transition-colors cursor-pointer"
              >
                Esqueci minha senha
              </button>
            </div>
            <div className="relative">
              <input
                id="auth-password"
                type={showPassword ? "text" : "password"}
                required
                autoComplete="current-password"
                placeholder="••••••••"
                value={password}
                onChange={(e) => {
                  setPassword(e.target.value);
                  if (error) setError("");
                }}
                className="wihub-input-line mt-1 pr-10"
              />
              <button
                type="button"
                aria-label={showPassword ? "Ocultar senha" : "Mostrar senha"}
                onClick={() => setShowPassword((v) => !v)}
                className="absolute right-0 top-1/2 -translate-y-1/2 p-1.5 text-[#f7f5ea]/45 hover:text-[#f7f5ea] transition-colors cursor-pointer"
              >
                {showPassword ? (
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-[18px] w-[18px]">
                    <path strokeLinecap="round" strokeLinejoin="round" d="M3 3l18 18M10.58 10.58a2 2 0 1 0 2.83 2.83M9.88 5.09A10.94 10.94 0 0 1 12 4.9c5 0 9.27 3.11 11 7.1a11.77 11.77 0 0 1-3.16 4.19M6.61 6.61A11.78 11.78 0 0 0 1 12c1.73 3.99 6 7.1 11 7.1 1.61 0 3.14-.35 4.52-.97" />
                  </svg>
                ) : (
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-[18px] w-[18px]">
                    <path strokeLinecap="round" strokeLinejoin="round" d="M1 12s4-7 11-7 11 7 11 7-4 7-11 7S1 12 1 12Z" />
                    <circle cx="12" cy="12" r="3" />
                  </svg>
                )}
              </button>
            </div>
          </div>

          <button
            type="submit"
            disabled={loading || !emailClean || !password}
            className="wihub-btn-primary w-full py-3.5 text-[15px]"
          >
            {loading ? "Entrando..." : "Entrar"}
          </button>
        </form>
      )}

      {/* ================= CADASTRO (E-MAIL + SENHA) ================= */}
      {mode === "register" && (
        <form onSubmit={handleRegister} noValidate className="space-y-5 wihub-enter-2">
          <div>
            <label htmlFor="reg-email" className="block text-[12.5px] font-medium text-[#f7f5ea]/70">
              E-mail
            </label>
            <input
              id="reg-email"
              type="email"
              required
              autoComplete="email"
              placeholder="voce@exemplo.com"
              value={email}
              onChange={(e) => {
                setEmail(e.target.value);
                if (error) setError("");
              }}
              className="wihub-input-line mt-1"
            />
          </div>

          <div>
            <label htmlFor="reg-password" className="block text-[12.5px] font-medium text-[#f7f5ea]/70">
              Senha
            </label>
            <input
              id="reg-password"
              type={showPassword ? "text" : "password"}
              required
              autoComplete="new-password"
              placeholder="Mínimo 6 caracteres"
              value={password}
              onChange={(e) => {
                setPassword(e.target.value);
                if (error) setError("");
              }}
              className="wihub-input-line mt-1"
            />
          </div>

          <div>
            <label htmlFor="reg-confirm" className="block text-[12.5px] font-medium text-[#f7f5ea]/70">
              Confirmar senha
            </label>
            <input
              id="reg-confirm"
              type={showPassword ? "text" : "password"}
              required
              autoComplete="new-password"
              placeholder="Repita sua senha"
              value={confirmPassword}
              onChange={(e) => {
                setConfirmPassword(e.target.value);
                if (error) setError("");
              }}
              className="wihub-input-line mt-1"
            />
          </div>

          <button
            type="submit"
            disabled={loading || !emailClean || !password || !confirmPassword}
            className="wihub-btn-primary w-full py-3.5 text-[15px]"
          >
            {loading ? "Criando conta..." : "Criar conta"}
          </button>
        </form>
      )}

      {/* ================= RECUPERAÇÃO POR CÓDIGO ================= */}
      {mode === "otp_email" && (
        <form onSubmit={handleRequestOtp} noValidate className="space-y-6 wihub-enter-2">
          <div>
            <label htmlFor="otp-email" className="block text-[12.5px] font-medium text-[#f7f5ea]/70">
              E-mail da sua conta
            </label>
            <input
              id="otp-email"
              type="email"
              required
              autoComplete="email"
              placeholder="voce@exemplo.com"
              value={email}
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
            className="wihub-btn-primary w-full py-3.5 text-[15px]"
          >
            {loading ? "Enviando código..." : "Enviar código de 6 dígitos"}
          </button>

          <button
            type="button"
            onClick={() => switchMode("login")}
            className="text-[13px] text-[#f7f5ea]/55 hover:text-[#f7f5ea] transition-colors cursor-pointer"
          >
            ← Voltar para e-mail e senha
          </button>
        </form>
      )}

      {mode === "otp_code" && (
        <form
          onSubmit={(e) => {
            e.preventDefault();
            void submitOtp(otpCode);
          }}
          className="space-y-6 wihub-enter-2"
        >
          {devCode && (
            <p className="border-l-2 border-[#ddf477] pl-3 text-xs text-[#f7f5ea]/80">
              Código: <strong className="wihub-tabular text-[#ddf477]">{devCode}</strong>
            </p>
          )}
          <div>
            <label htmlFor="otp-input" className="block text-[12.5px] font-medium text-[#f7f5ea]/70">
              Código enviado para {emailClean}
            </label>
            <input
              id="otp-input"
              type="text"
              inputMode="numeric"
              autoComplete="one-time-code"
              maxLength={6}
              required
              autoFocus
              placeholder="000000"
              value={otpCode}
              onChange={(e) => {
                const digits = e.target.value.replace(/\D/g, "").slice(0, 6);
                setOtpCode(digits);
                if (error) setError("");
                if (digits.length === 6) void submitOtp(digits);
              }}
              className="wihub-input-line wihub-tabular mt-2 text-[32px] font-bold tracking-[0.38em]"
            />
          </div>

          <button
            type="submit"
            disabled={loading || otpCode.length !== 6}
            className="wihub-btn-primary w-full py-3.5 text-[15px]"
          >
            {loading ? "Confirmando..." : "Confirmar e entrar"}
          </button>

          <button
            type="button"
            onClick={() => {
              setOtpCode("");
              switchMode("login");
            }}
            className="text-[13px] text-[#f7f5ea]/55 hover:text-[#f7f5ea] transition-colors cursor-pointer"
          >
            ← Voltar
          </button>
        </form>
      )}

      {error && (
        <p role="alert" className="border-l-2 border-[#ff8a8a] pl-3.5 text-[13px] text-[#ff9e9e]">
          {error}
        </p>
      )}

      {/* ================= DIVISÃO + BOTÃO GOOGLE ORIGINAL ================= */}
      {(mode === "login" || mode === "register") && (
        <div className="space-y-5 wihub-enter-3">
          <div className="flex items-center gap-4 text-[12px] text-[#f7f5ea]/45">
            <span className="h-px flex-1 bg-[#f7f5ea]/14" />
            <span>ou</span>
            <span className="h-px flex-1 bg-[#f7f5ea]/14" />
          </div>

          <a
            href={`/api/auth/google?next=${encodeURIComponent(nextPath)}`}
            className="wihub-btn-ghost w-full py-3.5 px-5 text-[14.5px] bg-[#f7f5ea]/[0.07]"
          >
            <GoogleOfficialIcon />
            <span>Continuar com o Google</span>
          </a>

          <p className="pt-1 text-center text-[13.5px] text-[#f7f5ea]/60">
            {mode === "login" ? (
              <>
                Não tem conta?{" "}
                <button
                  type="button"
                  onClick={() => switchMode("register")}
                  className="font-semibold text-[#ddf477] hover:underline cursor-pointer"
                >
                  Criar conta
                </button>
              </>
            ) : (
              <>
                Já tem conta?{" "}
                <button
                  type="button"
                  onClick={() => switchMode("login")}
                  className="font-semibold text-[#ddf477] hover:underline cursor-pointer"
                >
                  Entrar
                </button>
              </>
            )}
          </p>
        </div>
      )}
    </div>
  );
}
