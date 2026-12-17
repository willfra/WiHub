import { cookies } from "next/headers";
import { getSql } from "./db";
import { generateOtp6, randomTokenHex, sha256Hex, timingSafeEqualHex } from "./crypto";
import { recordOperationalEvent } from "./auditEvents";

export const SESSION_COOKIE_NAME = "wihub_session";
const SESSION_TTL_DAYS = 30;
const OTP_TTL_MINUTES = 10;
const OTP_MAX_ATTEMPTS = 5;
const HANDOFF_TTL_MS = 20 * 60 * 1000;
const HANDOFF_REUSE_MIN_REMAINING_MS = 5 * 60 * 1000;

// Per-instance cache of recently issued handoff tokens so 4s paywall polling reuses
// an unconsumed token with >5min remaining without unnecessary Neon writes.
const recentHandoffTokens = new Map<string, { raw: string; hash: string; expiresAtMs: number }>();

export interface AuthUser {
  id: string;
  email: string;
  name: string;
  isExempt: boolean;
  trialUsed: boolean;
}

export function normalizeEmail(raw: string): string {
  return raw.trim().toLowerCase();
}

export function isValidEmail(email: string): boolean {
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email);
}

export async function findOrCreateUserByEmail(email: string, name = "", googleSub?: string): Promise<AuthUser> {
  const sql = getSql();
  const cleanEmail = normalizeEmail(email);

  if (googleSub) {
    const bySub = await sql`
      SELECT id, email, name, is_exempt, trial_used
      FROM users WHERE google_sub = ${googleSub} LIMIT 1
    `;
    if (bySub.length > 0) {
      const r = bySub[0];
      return {
        id: r.id as string,
        email: r.email as string,
        name: (r.name as string) || "",
        isExempt: Boolean(r.is_exempt),
        trialUsed: Boolean(r.trial_used),
      };
    }
  }

  const existing = await sql`
    SELECT id, email, name, is_exempt, trial_used, google_sub
    FROM users WHERE email = ${cleanEmail} LIMIT 1
  `;
  if (existing.length > 0) {
    const r = existing[0];
    if (googleSub && !r.google_sub) {
      await sql`
        UPDATE users
        SET google_sub = ${googleSub},
            name = CASE WHEN name = '' THEN ${name} ELSE name END,
            updated_at = NOW()
        WHERE id = ${r.id}
      `;
    }
    return {
      id: r.id as string,
      email: r.email as string,
      name: ((r.name as string) || name).trim(),
      isExempt: Boolean(r.is_exempt),
      trialUsed: Boolean(r.trial_used),
    };
  }

  const inserted = await sql`
    INSERT INTO users (email, name, google_sub)
    VALUES (${cleanEmail}, ${name.trim()}, ${googleSub ?? null})
    RETURNING id, email, name, is_exempt, trial_used
  `;
  const row = inserted[0];
  await sql`
    INSERT INTO subscriptions (user_id) VALUES (${row.id}) ON CONFLICT (user_id) DO NOTHING
  `;
  return {
    id: row.id as string,
    email: row.email as string,
    name: (row.name as string) || "",
    isExempt: Boolean(row.is_exempt),
    trialUsed: Boolean(row.trial_used),
  };
}

export async function createWebSession(userId: string): Promise<string> {
  const sql = getSql();
  const rawToken = randomTokenHex(32);
  const hash = sha256Hex(rawToken);
  const expiresAt = new Date(Date.now() + SESSION_TTL_DAYS * 86400 * 1000);
  await sql`
    INSERT INTO web_sessions (user_id, token_hash, expires_at)
    VALUES (${userId}, ${hash}, ${expiresAt.toISOString()})
  `;
  const jar = await cookies();
  jar.set(SESSION_COOKIE_NAME, rawToken, {
    httpOnly: true,
    sameSite: "lax",
    secure: process.env.NODE_ENV === "production",
    path: "/",
    expires: expiresAt,
  });
  return rawToken;
}

export async function destroyWebSession(): Promise<void> {
  const jar = await cookies();
  const rawToken = jar.get(SESSION_COOKIE_NAME)?.value;
  if (rawToken) {
    const sql = getSql();
    await sql`DELETE FROM web_sessions WHERE token_hash = ${sha256Hex(rawToken)}`;
  }
  jar.delete(SESSION_COOKIE_NAME);
}

export async function getSessionUser(): Promise<AuthUser | null> {
  const jar = await cookies();
  const rawToken = jar.get(SESSION_COOKIE_NAME)?.value;
  if (!rawToken) return null;
  const sql = getSql();
  const rows = await sql`
    SELECT u.id, u.email, u.name, u.is_exempt, u.trial_used
    FROM web_sessions s
    JOIN users u ON u.id = s.user_id
    WHERE s.token_hash = ${sha256Hex(rawToken)}
      AND s.expires_at > NOW()
    LIMIT 1
  `;
  if (rows.length === 0) return null;
  const r = rows[0];
  return {
    id: r.id as string,
    email: r.email as string,
    name: (r.name as string) || "",
    isExempt: Boolean(r.is_exempt),
    trialUsed: Boolean(r.trial_used),
  };
}

export async function consumeSupportHandoffToken(rawToken: string): Promise<AuthUser | null> {
  if (!rawToken || rawToken.length < 16) return null;
  const sql = getSql();
  const hash = sha256Hex(rawToken);
  const rows = await sql`
    UPDATE support_handoff_tokens
    SET consumed_at = NOW()
    WHERE token_hash = ${hash}
      AND consumed_at IS NULL
      AND expires_at > NOW()
    RETURNING user_id
  `;
  if (rows.length === 0) return null;
  const userId = rows[0].user_id as string;
  recentHandoffTokens.delete(userId);
  const uRows = await sql`
    SELECT id, email, name, is_exempt, trial_used FROM users WHERE id = ${userId} LIMIT 1
  `;
  if (uRows.length === 0) return null;
  await createWebSession(userId);
  const r = uRows[0];
  return {
    id: r.id as string,
    email: r.email as string,
    name: (r.name as string) || "",
    isExempt: Boolean(r.is_exempt),
    trialUsed: Boolean(r.trial_used),
  };
}

export async function issueSupportHandoffToken(userId: string): Promise<string> {
  const sql = getSql();
  const nowMs = Date.now();

  // Reuse an unconsumed token for the same user when >5 minutes remain, avoiding DB writes during 4s polling
  const cached = recentHandoffTokens.get(userId);
  if (cached && cached.expiresAtMs - nowMs > HANDOFF_REUSE_MIN_REMAINING_MS) {
    const stillValid = await sql`
      SELECT 1 FROM support_handoff_tokens
      WHERE token_hash = ${cached.hash}
        AND consumed_at IS NULL
        AND expires_at > NOW() + INTERVAL '5 minutes'
      LIMIT 1
    `;
    if (stillValid.length > 0) {
      return cached.raw;
    }
    recentHandoffTokens.delete(userId);
  }

  const raw = randomTokenHex(24);
  const hash = sha256Hex(raw);
  const expiresAtMs = nowMs + HANDOFF_TTL_MS;
  await sql`
    INSERT INTO support_handoff_tokens (user_id, token_hash, expires_at)
    VALUES (${userId}, ${hash}, ${new Date(expiresAtMs).toISOString()})
  `;
  if (recentHandoffTokens.size > 2000) {
    recentHandoffTokens.clear();
  }
  recentHandoffTokens.set(userId, { raw, hash, expiresAtMs });

  // Opportunistic cleanup: purge expired tokens and cap unconsumed tokens per user
  void sql`
    DELETE FROM support_handoff_tokens
    WHERE expires_at < NOW() - INTERVAL '5 minutes'
       OR (
         user_id = ${userId}
         AND consumed_at IS NULL
         AND id NOT IN (
           SELECT id
           FROM support_handoff_tokens
           WHERE user_id = ${userId} AND consumed_at IS NULL
           ORDER BY created_at DESC
           LIMIT 5
         )
       )
  `.catch(() => {});
  return raw;
}

export async function requestEmailOtp(email: string): Promise<{ sent: boolean; devCode?: string; error?: string }> {
  const cleanEmail = normalizeEmail(email);
  if (!isValidEmail(cleanEmail)) {
    return { sent: false, error: "Informe um e-mail válido." };
  }
  const sql = getSql();

  // Basic rate limit: max 5 codes per 15 minutes per e-mail
  const recent = await sql`
    SELECT COUNT(*)::int AS cnt
    FROM auth_otp_codes
    WHERE email = ${cleanEmail}
      AND created_at > NOW() - INTERVAL '15 minutes'
  `;
  if (Number(recent[0]?.cnt ?? 0) >= 5) {
    return { sent: false, error: "Muitas tentativas. Aguarde alguns minutos e tente novamente." };
  }

  const code = generateOtp6();
  const codeHash = sha256Hex(`${cleanEmail}:${code}`);
  const expiresAt = new Date(Date.now() + OTP_TTL_MINUTES * 60 * 1000);

  await sql`
    INSERT INTO auth_otp_codes (email, code_hash, expires_at)
    VALUES (${cleanEmail}, ${codeHash}, ${expiresAt.toISOString()})
  `;

  const resendKey = process.env.RESEND_API_KEY?.trim();
  if (resendKey) {
    const configuredFrom = process.env.RESEND_FROM_EMAIL?.trim() || "WiHub <onboarding@resend.dev>";
    const html = `
      <div style="font-family:system-ui,sans-serif;background:#081413;color:#F7F5EA;padding:32px;border-radius:12px;max-width:460px">
        <h2 style="color:#DDF477;margin-top:0">WiHub</h2>
        <p>Use o código abaixo para entrar na sua conta e conectar sua TV:</p>
        <div style="font-size:32px;font-weight:800;letter-spacing:8px;background:#102927;color:#DDF477;padding:16px 24px;border-radius:10px;text-align:center;margin:20px 0">${code}</div>
        <p style="font-size:13px;color:#B8C2BD">Este código expira em ${OTP_TTL_MINUTES} minutos. Se você não solicitou, pode ignorar este e-mail.</p>
      </div>
    `;
    const sendViaResend = (from: string) =>
      fetch("https://api.resend.com/emails", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${resendKey}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({
          from,
          to: [cleanEmail],
          subject: `Seu código de acesso WiHub: ${code}`,
          html,
        }),
      });

    let resp: Response;
    try {
      resp = await sendViaResend(configuredFrom);
    } catch (networkErr) {
      console.error("[WiHub Resend] Network error:", networkErr);
      void recordOperationalEvent({
        category: "auth_otp_resend",
        severity: "error",
        code: "resend_network_error",
        message: networkErr instanceof Error ? networkErr.message : "Network error sending OTP",
        metadata: { fromDomain: configuredFrom.split("@")[1]?.replace(/>$/, "") ?? "" },
      });
      return {
        sent: false,
        error: "Não foi possível enviar o e-mail agora. Tente entrar com Google ou tente novamente.",
      };
    }
    if (!resp.ok && configuredFrom !== "WiHub <onboarding@resend.dev>") {
      const errText = await resp.text().catch(() => "");
      if (resp.status === 403 || errText.toLowerCase().includes("domain")) {
        console.warn("[WiHub Resend] Configured domain not verified, falling back to onboarding@resend.dev");
        void recordOperationalEvent({
          category: "auth_otp_resend",
          severity: "warn",
          code: "resend_domain_fallback",
          message: `HTTP ${resp.status} fallback to onboarding@resend.dev`,
          metadata: { status: resp.status },
        });
        resp = await sendViaResend("WiHub <onboarding@resend.dev>");
      }
    }
    if (!resp.ok) {
      const errDetail = await resp.text().catch(() => "");
      console.error("[WiHub Resend] Send failed:", resp.status, errDetail);
      void recordOperationalEvent({
        category: "auth_otp_resend",
        severity: "error",
        code: `resend_http_${resp.status}`,
        message: errDetail.slice(0, 300),
        metadata: { status: resp.status },
      });
      return {
        sent: false,
        error: "Não foi possível enviar o e-mail agora. Tente entrar com Google ou tente novamente.",
      };
    }
    return { sent: true };
  }

  // Dev/sandbox fallback when RESEND_API_KEY is not configured yet
  console.log(`[WiHub OTP DEV] ${cleanEmail} -> ${code}`);
  const exposeDevCode = process.env.NODE_ENV !== "production" || process.env.WIHUB_ALLOW_SANDBOX_PAYMENTS === "true";
  return { sent: true, devCode: exposeDevCode ? code : undefined };
}

export async function verifyEmailOtp(
  email: string,
  code: string
): Promise<{ user?: AuthUser; error?: string }> {
  const cleanEmail = normalizeEmail(email);
  const cleanCode = code.replace(/\D/g, "");
  if (!isValidEmail(cleanEmail) || cleanCode.length !== 6) {
    return { error: "Informe o e-mail e o código de 6 dígitos." };
  }

  const sql = getSql();
  const rows = await sql`
    SELECT id, code_hash, attempts, expires_at
    FROM auth_otp_codes
    WHERE email = ${cleanEmail}
      AND consumed_at IS NULL
    ORDER BY created_at DESC
    LIMIT 1
  `;
  if (rows.length === 0) {
    return { error: "Código não encontrado ou expirado. Solicite um novo." };
  }
  const otp = rows[0];
  if (new Date(otp.expires_at as string).getTime() < Date.now()) {
    return { error: "Código expirado. Solicite um novo código." };
  }
  if (Number(otp.attempts) >= OTP_MAX_ATTEMPTS) {
    return { error: "Limite de tentativas excedido. Solicite um novo código." };
  }

  const expectedHash = sha256Hex(`${cleanEmail}:${cleanCode}`);
  const ok = timingSafeEqualHex(expectedHash, otp.code_hash as string);
  if (!ok) {
    await sql`UPDATE auth_otp_codes SET attempts = attempts + 1 WHERE id = ${otp.id}`;
    return { error: "Código incorreto. Verifique os 6 dígitos." };
  }

  await sql`UPDATE auth_otp_codes SET consumed_at = NOW() WHERE id = ${otp.id}`;
  const user = await findOrCreateUserByEmail(cleanEmail);
  await createWebSession(user.id);
  return { user };
}
