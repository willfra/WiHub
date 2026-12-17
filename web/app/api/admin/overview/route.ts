import { NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/adminAuth";
import { getAdminOverviewMetrics, parseAdminRange } from "@/lib/adminMetrics";

export async function GET(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const url = new URL(req.url);
    const range = parseAdminRange(url.searchParams.get("range"));
    const data = await getAdminOverviewMetrics(range);
    return NextResponse.json(data);
  } catch (err) {
    console.error("[admin/overview]", err);
    return NextResponse.json({ error: "Erro ao carregar visão geral do painel." }, { status: 500 });
  }
}
