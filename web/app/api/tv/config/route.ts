import { NextResponse } from "next/server";
import { getSql } from "@/lib/db";
import { sha256Hex } from "@/lib/crypto";
import { getUserTvPreferences } from "@/lib/preferences";

export async function GET(req: Request) {
  try {
    const authHeader = req.headers.get("authorization") ?? "";
    const rawToken = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
    if (rawToken.length < 16) {
      return NextResponse.json({ error: "Não autenticado." }, { status: 401 });
    }

    const sql = getSql();
    const tokenHash = sha256Hex(rawToken);
    const devRows = await sql`
      SELECT id, user_id, revoked_at
      FROM devices
      WHERE token_hash = ${tokenHash}
      LIMIT 1
    `;
    if (devRows.length === 0) {
      return NextResponse.json({ error: "Dispositivo desconhecido.", code: "DEVICE_NOT_FOUND" }, { status: 401 });
    }
    const dev = devRows[0];
    if (dev.revoked_at) {
      return NextResponse.json({ error: "TV desvinculada da conta.", code: "DEVICE_REVOKED" }, { status: 401 });
    }

    const userId = dev.user_id as string;
    const saved = await getUserTvPreferences(userId);

    return NextResponse.json({
      config: saved?.config ?? null,
      updatedAt: saved?.updatedAt ?? null,
    });
  } catch (err) {
    console.error("[tv/config]", err);
    return NextResponse.json({ error: "Erro ao carregar preferências da TV." }, { status: 500 });
  }
}
