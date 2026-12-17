import { NextResponse } from "next/server";
import { requireAdminUser } from "@/lib/adminAuth";
import { getRemoteRules, updateRemoteRules } from "@/lib/remoteRules";

export async function GET() {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const rules = await getRemoteRules();
    return NextResponse.json({ rules });
  } catch (err) {
    console.error("[admin/remote-rules GET]", err);
    return NextResponse.json({ error: "Erro ao ler regras remotas." }, { status: 500 });
  }
}

export async function PUT(req: Request) {
  try {
    const auth = await requireAdminUser();
    if (!auth.ok) return auth.response;

    const body = (await req.json()) as {
      demotedStreamHosts?: unknown;
      blockedStreamHosts?: unknown;
      deadIptvHosts?: unknown;
      notes?: string;
    };

    const rules = await updateRemoteRules(auth.admin.id, {
      demotedStreamHosts: body.demotedStreamHosts,
      blockedStreamHosts: body.blockedStreamHosts,
      deadIptvHosts: body.deadIptvHosts,
      notes: body.notes,
    });
    return NextResponse.json({ ok: true, rules });
  } catch (err) {
    console.error("[admin/remote-rules PUT]", err);
    return NextResponse.json({ error: "Erro ao atualizar regras remotas." }, { status: 500 });
  }
}
