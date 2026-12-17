import { NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/adminAuth";
import { getAdminStabilityMetrics, parseAdminRange } from "@/lib/adminMetrics";

export async function GET(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const url = new URL(req.url);
    const range = parseAdminRange(url.searchParams.get("range"));
    const data = await getAdminStabilityMetrics(range);
    return NextResponse.json(data);
  } catch (err) {
    console.error("[admin/stability]", err);
    return NextResponse.json({ error: "Erro ao carregar métricas de estabilidade e hardware." }, { status: 500 });
  }
}
