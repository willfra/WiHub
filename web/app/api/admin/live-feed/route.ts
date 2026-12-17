import { NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/adminAuth";
import { getAdminLiveFeed } from "@/lib/adminMetrics";

/**
 * Ultra-lightweight live event stream endpoint used by the NOC / Datacenter
 * terminal and 5s live polling mode. Zero COUNT(*) and strictly zero PII.
 */
export async function GET(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const url = new URL(req.url);
    const rawLimit = Number(url.searchParams.get("limit") ?? "45");
    const limit = Number.isFinite(rawLimit) ? Math.max(10, Math.min(80, Math.round(rawLimit))) : 45;

    const feed = await getAdminLiveFeed(limit);
    return NextResponse.json(feed);
  } catch (err) {
    console.error("[admin/live-feed]", err);
    return NextResponse.json({ error: "Erro ao carregar feed ao vivo." }, { status: 500 });
  }
}
