import { NextResponse } from "next/server";
import { getSessionUser, normalizeEmail, type AuthUser } from "./auth";
import { ensureAuditAndTelemetrySchema, getSql } from "./db";

export interface AdminUser extends AuthUser {
  isAdmin: true;
}

export function parseAdminEmails(rawEnv: string | undefined = process.env.WIHUB_ADMIN_EMAILS): string[] {
  if (!rawEnv) return [];
  return Array.from(
    new Set(
      rawEnv
        .split(/[,;\s]+/)
        .map((s) => normalizeEmail(s))
        .filter((s) => s.includes("@"))
    )
  );
}

export function isAdminEmail(
  email: string,
  rawEnv: string | undefined = process.env.WIHUB_ADMIN_EMAILS
): boolean {
  const clean = normalizeEmail(email);
  if (!clean) return false;
  return parseAdminEmails(rawEnv).includes(clean);
}

/**
 * Checks whether the currently logged-in web session belongs to an admin user.
 * Supports automatic first-access bootstrap via WIHUB_ADMIN_EMAILS, promoting users.is_admin = TRUE.
 */
export async function getAdminSessionUser(): Promise<AdminUser | null> {
  const user = await getSessionUser();
  if (!user) return null;

  const sql = getSql();
  await ensureAuditAndTelemetrySchema(sql);

  const rows = await sql`
    SELECT is_admin FROM users WHERE id = ${user.id} LIMIT 1
  `;
  const dbIsAdmin = Boolean(rows[0]?.is_admin);
  if (dbIsAdmin) {
    return { ...user, isAdmin: true };
  }

  if (isAdminEmail(user.email)) {
    await sql`UPDATE users SET is_admin = TRUE, updated_at = NOW() WHERE id = ${user.id}`;
    return { ...user, isAdmin: true };
  }

  return null;
}

export type AdminAuthResult =
  | { ok: true; admin: AdminUser }
  | { ok: false; response: NextResponse };

export async function requireAdminUser(): Promise<AdminAuthResult> {
  const session = await getSessionUser();
  if (!session) {
    return {
      ok: false,
      response: NextResponse.json({ error: "Faça login para acessar o painel administrativo." }, { status: 401 }),
    };
  }
  const admin = await getAdminSessionUser();
  if (!admin) {
    return {
      ok: false,
      response: NextResponse.json({ error: "Acesso restrito a administradores do WiHub." }, { status: 403 }),
    };
  }
  return { ok: true, admin };
}

export async function recordAdminAuditLog(params: {
  adminUserId: string;
  action: string;
  targetType?: string;
  targetId?: string;
  details?: Record<string, unknown>;
}): Promise<void> {
  try {
    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);
    await sql`
      INSERT INTO admin_audit_logs (admin_user_id, action, target_type, target_id, details_json)
      VALUES (
        ${params.adminUserId},
        ${params.action.slice(0, 80)},
        ${(params.targetType ?? "").slice(0, 48)},
        ${(params.targetId ?? "").slice(0, 120)},
        ${JSON.stringify(params.details ?? {})}::jsonb
      )
    `;
  } catch (err) {
    console.error("[admin/audit_log]", err);
  }
}
