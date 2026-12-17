import { NextResponse } from "next/server";
import { recordAdminAuditLog, requireAdminUser } from "@/lib/adminAuth";
import { runAuditRollupAndPurge, verifyCronSecret } from "@/lib/auditRetention";
import { getSql } from "@/lib/db";

/**
 * Automatic Vercel Cron endpoint (`GET` with `Authorization: Bearer <CRON_SECRET>`).
 * Runs daily idempotent rollups first, then purges raw records past 60d / crashes past 90d.
 */
export async function GET(req: Request) {
  try {
    if (!process.env.CRON_SECRET?.trim()) {
      return NextResponse.json(
        { error: "CRON_SECRET não configurado no servidor." },
        { status: 503 }
      );
    }
    if (!verifyCronSecret(req.headers.get("authorization"), process.env.CRON_SECRET)) {
      return NextResponse.json({ error: "Não autorizado." }, { status: 401 });
    }

    const summary = await runAuditRollupAndPurge(getSql());
    return NextResponse.json({
      ok: true,
      trigger: "vercel_cron",
      ...summary,
    });
  } catch (err) {
    console.error("[admin/maintenance GET]", err);
    return NextResponse.json({ error: "Falha ao executar manutenção agendada." }, { status: 500 });
  }
}

/**
 * Manual admin trigger from `/admin` (Tab 5 — Operação), authenticated by `requireAdminUser()`
 * and recorded in `admin_audit_logs`.
 */
export async function POST() {
  const auth = await requireAdminUser();
  if (!auth.ok) return auth.response;

  try {
    const summary = await runAuditRollupAndPurge(getSql());
    await recordAdminAuditLog({
      adminUserId: auth.admin.id,
      action: "maintenance_rollup_purge",
      targetType: "database",
      targetId: "retention_60d_90d",
      details: {
        rollupRowsUpserted: summary.rollupRowsUpserted,
        purged: summary.purged,
      },
    });
    return NextResponse.json({
      ok: true,
      trigger: "admin_manual",
      ...summary,
    });
  } catch (err) {
    console.error("[admin/maintenance POST]", err);
    return NextResponse.json({ error: "Falha ao executar rollup e expurgo." }, { status: 500 });
  }
}
