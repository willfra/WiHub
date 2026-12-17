import { NextResponse } from "next/server";
import { recordAdminAuditLog, requireAdminUser } from "@/lib/adminAuth";
import { normalizeEmail } from "@/lib/auth";
import { ensureAuditAndTelemetrySchema, getSql } from "@/lib/db";

/**
 * Lists currently exempt accounts or searches a specific account by email for audited is_exempt management.
 * Strictly isolated to this account-admin endpoint (technical telemetry views never expose users.email).
 */
export async function GET(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);

    const url = new URL(req.url);
    const q = normalizeEmail(url.searchParams.get("q") ?? "");

    const rows = q
      ? await sql`
          SELECT u.id, u.email, u.name, u.is_exempt, u.is_admin, u.created_at,
                 COUNT(d.id) FILTER (WHERE d.revoked_at IS NULL)::int AS active_devices
          FROM users u
          LEFT JOIN devices d ON d.user_id = u.id
          WHERE u.email ILIKE ${`%${q}%`}
          GROUP BY u.id
          ORDER BY u.is_exempt DESC, u.created_at DESC
          LIMIT 25
        `
      : await sql`
          SELECT u.id, u.email, u.name, u.is_exempt, u.is_admin, u.created_at,
                 COUNT(d.id) FILTER (WHERE d.revoked_at IS NULL)::int AS active_devices
          FROM users u
          LEFT JOIN devices d ON d.user_id = u.id
          WHERE u.is_exempt = TRUE OR u.is_admin = TRUE
          GROUP BY u.id
          ORDER BY u.created_at DESC
          LIMIT 50
        `;

    return NextResponse.json({
      users: rows.map((r) => ({
        id: String(r.id),
        email: String(r.email),
        name: String(r.name || ""),
        isExempt: Boolean(r.is_exempt),
        isAdmin: Boolean(r.is_admin),
        activeDevices: Number(r.active_devices ?? 0),
        createdAt: new Date(r.created_at as string).toISOString(),
      })),
    });
  } catch (err) {
    console.error("[admin/users/exempt GET]", err);
    return NextResponse.json({ error: "Erro ao consultar contas isentas." }, { status: 500 });
  }
}

export async function POST(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const body = (await req.json()) as {
      userId?: string;
      email?: string;
      isExempt?: boolean;
      reason?: string;
    };

    if (typeof body.isExempt !== "boolean") {
      return NextResponse.json({ error: "Informe isExempt (true ou false)." }, { status: 400 });
    }

    const sql = getSql();
    await ensureAuditAndTelemetrySchema(sql);

    const targetEmail = normalizeEmail(body.email ?? "");
    const targetId = typeof body.userId === "string" ? body.userId.trim() : "";
    if (!targetId && !targetEmail) {
      return NextResponse.json({ error: "Informe userId ou email da conta." }, { status: 400 });
    }

    const found = targetId
      ? await sql`SELECT id, email, is_exempt FROM users WHERE id = ${targetId} LIMIT 1`
      : await sql`SELECT id, email, is_exempt FROM users WHERE email = ${targetEmail} LIMIT 1`;

    if (found.length === 0) {
      return NextResponse.json({ error: "Conta não encontrada." }, { status: 404 });
    }

    const target = found[0];
    const previous = Boolean(target.is_exempt);
    const next = body.isExempt;

    await sql`
      UPDATE users
      SET is_exempt = ${next}, updated_at = NOW()
      WHERE id = ${target.id}
    `;

    await recordAdminAuditLog({
      adminUserId: auth.admin.id,
      action: next ? "user_exempt_granted" : "user_exempt_revoked",
      targetType: "users",
      targetId: String(target.id),
      details: {
        previousIsExempt: previous,
        nextIsExempt: next,
        reason: typeof body.reason === "string" ? body.reason.trim().slice(0, 200) : "",
      },
    });

    return NextResponse.json({
      ok: true,
      userId: String(target.id),
      isExempt: next,
    });
  } catch (err) {
    console.error("[admin/users/exempt POST]", err);
    return NextResponse.json({ error: "Erro ao atualizar status is_exempt." }, { status: 500 });
  }
}
