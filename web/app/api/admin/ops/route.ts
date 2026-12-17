import { NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/adminAuth";
import { getAdminOpsMetrics } from "@/lib/adminMetrics";

/**
 * On-demand Neon Postgres & Operations telemetry for Tab 06 (OPS & DATABASE).
 * Uses pg_stat_user_tables + pg_total_relation_size (zero heavy COUNT(*)) and
 * is never invoked during fast 5s live polling.
 */
export async function GET() {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const data = await getAdminOpsMetrics();
    return NextResponse.json(data);
  } catch (err) {
    console.error("[admin/ops]", err);
    return NextResponse.json({ error: "Erro ao carregar métricas operacionais e do banco." }, { status: 500 });
  }
}
