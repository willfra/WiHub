import { NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/adminAuth";
import { getAdminSourcesMetrics, parseAdminRange } from "@/lib/adminMetrics";

export async function GET(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const url = new URL(req.url);
    const range = parseAdminRange(url.searchParams.get("range"));
    const reason = url.searchParams.get("reason");
    const data = await getAdminSourcesMetrics(range, reason);
    return NextResponse.json(data);
  } catch (err) {
    console.error("[admin/sources]", err);
    return NextResponse.json({ error: "Erro ao carregar métricas de fontes e add-ons." }, { status: 500 });
  }
}
